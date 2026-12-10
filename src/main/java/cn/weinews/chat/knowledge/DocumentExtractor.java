package cn.weinews.chat.knowledge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
public class DocumentExtractor {
  public Extracted extract(MultipartFile file) {
    if (file.isEmpty() || file.getSize() > 10 * 1024 * 1024)
      throw new RagException("文档不能为空且不能超过10MB。");
    String original = file.getOriginalFilename() == null ? "document" : file.getOriginalFilename();
    String name = original.replace('\\', '/');
    name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "");
    if (name.length() > 160) throw new RagException("文件名不能超过160个字符。");
    String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    try {
      String text =
          switch (extension) {
            case "txt", "md" -> decode(file.getBytes());
            case "pdf" -> {
              try (var document = Loader.loadPDF(file.getBytes())) {
                if (document.getNumberOfPages() > 300) throw new RagException("PDF不能超过300页。");
                yield new PDFTextStripper().getText(document);
              }
            }
            case "docx" -> {
              try (var document = new XWPFDocument(file.getInputStream());
                  var extractor = new XWPFWordExtractor(document)) {
                yield extractor.getText();
              }
            }
            default -> throw new RagException("支持 UTF-8 TXT、Markdown、文本型 PDF 和 DOCX 文档。");
          };
      text = text.replace("\r\n", "\n").replace('\r', '\n').replace("\uFEFF", "").strip();
      if (text.isBlank()) throw new RagException("文档未提取到文字。扫描PDF请先进行OCR识别。");
      if (text.length() > 160000) throw new RagException("提取文字超过16万个字符，请拆分文档后上传。");
      return new Extracted(name, text);
    } catch (IOException error) {
      throw new RagException("无法解析文档，请检查文件格式、加密状态和编码。");
    } catch (RuntimeException error) {
      if (error instanceof RagException) throw error;
      throw new RagException("无法解析文档，请检查文件是否损坏或加密。");
    }
  }

  private String decode(byte[] bytes) throws CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
  }

  public record Extracted(String filename, String text) {}
}
