package cn.weinews.chat.knowledge;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class RagException extends ResponseStatusException {
  public RagException(String message) {
    super(HttpStatus.BAD_REQUEST, message);
  }

  public RagException(HttpStatus status, String message) {
    super(status, message);
  }
}
