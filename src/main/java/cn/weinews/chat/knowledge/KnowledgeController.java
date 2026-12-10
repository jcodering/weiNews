package cn.weinews.chat.knowledge;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {
  private final KnowledgeService service;
  private final KnowledgeCatalog catalog;

  public KnowledgeController(KnowledgeService service, KnowledgeCatalog catalog) {
    this.service = service;
    this.catalog = catalog;
  }

  @GetMapping("/status")
  public KnowledgeService.Status status() {
    return service.status();
  }

  @GetMapping("/documents")
  public List<KnowledgeDocument.Summary> documents() {
    return catalog.all().stream().map(KnowledgeDocument::summary).toList();
  }

  @GetMapping("/documents/{id}")
  public KnowledgeDocument document(@PathVariable String id) {
    return catalog.get(id);
  }

  @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public KnowledgeDocument preview(
      @RequestParam MultipartFile file,
      @RequestParam ChunkOptions.Strategy strategy,
      @RequestParam(defaultValue = "512") int maxTokens,
      @RequestParam(defaultValue = "64") int overlapTokens,
      @RequestParam(defaultValue = "0.75") double semanticThreshold) {
    return service.preview(
        file, new ChunkOptions(strategy, maxTokens, overlapTokens, semanticThreshold));
  }

  @PostMapping("/documents/{id}/index")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public KnowledgeDocument index(@PathVariable String id) {
    return service.index(id);
  }

  @DeleteMapping("/documents/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@PathVariable String id) {
    service.delete(id);
  }
}
