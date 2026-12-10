package cn.weinews.chat.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class DocumentExtractorTest {
  private final DocumentExtractor extractor = new DocumentExtractor();

  @Test
  void decodesUtf8NormalizesNewlinesAndUsesOnlyTheFilename() {
    var extracted =
        extractor.extract(
            file("../../报销.md", "\uFEFF公司政策\r\n交通费上限100元。".getBytes(StandardCharsets.UTF_8)));
    assertThat(extracted.filename()).isEqualTo("报销.md");
    assertThat(extracted.text()).isEqualTo("公司政策\n交通费上限100元。");
  }

  @Test
  void extractsDocxAndTextPdf() throws Exception {
    try (var docx = new XWPFDocument();
        var output = new ByteArrayOutputStream()) {
      docx.createParagraph().createRun().setText("交通报销上限100元。");
      docx.write(output);
      assertThat(extractor.extract(file("policy.docx", output.toByteArray())).text())
          .contains("交通报销上限100元");
    }
    try (var pdf = new PDDocument();
        var output = new ByteArrayOutputStream()) {
      PDPage page = new PDPage();
      pdf.addPage(page);
      try (var content = new PDPageContentStream(pdf, page)) {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        content.newLineAtOffset(50, 700);
        content.showText("Travel allowance: 100 CNY.");
        content.endText();
      }
      pdf.save(output);
      assertThat(extractor.extract(file("policy.pdf", output.toByteArray())).text())
          .contains("100 CNY");
    }
  }

  @Test
  void rejectsUnsupportedEmptyInvalidUtf8AndImageOnlyDocuments() throws Exception {
    assertThatThrownBy(() -> extractor.extract(file("test.exe", new byte[] {1})))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(() -> extractor.extract(file("test.txt", new byte[0])))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(() -> extractor.extract(file("test.txt", new byte[] {(byte) 0xff})))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(() -> extractor.extract(file("test.pdf", new byte[] {1, 2})))
        .isInstanceOf(RagException.class);
    try (var pdf = new PDDocument();
        var output = new ByteArrayOutputStream()) {
      pdf.addPage(new PDPage());
      pdf.save(output);
      assertThatThrownBy(() -> extractor.extract(file("scan.pdf", output.toByteArray())))
          .isInstanceOf(RagException.class)
          .hasMessageContaining("OCR");
    }
  }

  private MockMultipartFile file(String name, byte[] bytes) {
    return new MockMultipartFile("file", name, "application/octet-stream", bytes);
  }
}
