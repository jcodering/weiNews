package cn.weinews.chat.knowledge;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** All strategies use the same real tokenizer (cl100k_base), independent of chat provider. */
@Component
public class TokenCodec {
  private final Encoding encoding =
      Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

  public int count(String text) {
    return encoding.countTokensOrdinary(text);
  }

  public List<String> windows(String text, int size, int overlap) {
    // Slice the original Unicode text at code-point boundaries, never decode half a UTF-8 token.
    int[] points = text.codePoints().toArray();
    List<String> chunks = new ArrayList<>();
    int start = 0;
    while (start < points.length) {
      int low = start + 1;
      int high = Math.min(points.length, start + size * 8);
      int end = low;
      while (low <= high) {
        int middle = (low + high) >>> 1;
        if (count(new String(points, start, middle - start)) <= size) {
          end = middle;
          low = middle + 1;
        } else high = middle - 1;
      }
      String part = new String(points, start, end - start);
      if (!part.isBlank()) chunks.add(part);
      if (end == points.length) break;
      int next = end;
      if (overlap > 0) {
        int tail = end;
        while (tail > start + 1 && count(new String(points, tail - 1, end - tail + 1)) <= overlap)
          tail--;
        next = tail;
      }
      start = Math.max(start + 1, next);
    }
    return chunks;
  }
}
