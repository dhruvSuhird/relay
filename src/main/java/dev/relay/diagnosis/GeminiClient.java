package dev.relay.diagnosis;

import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import java.io.IOException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.stereotype.Component;

/** Asks Google's model once. The only class that knows which AI Relay uses. */
@Component
@KeyIsSet
class GeminiClient implements AutoCloseable {

  /** Far more than an answer needs, but the model's own thinking counts too. */
  private static final int MAX_TOKENS = 4096;

  private final Client google;
  private final ChatClient chat;

  GeminiClient(DiagnosisProperties properties) {
    HttpOptions.Builder http =
        HttpOptions.builder()
            // The stable version of the API doesn't support fixed answer formats yet.
            .apiVersion("v1beta")
            .timeout((int) properties.timeout().toMillis())
            // DiagnosisJob decides when to try again.
            .retryOptions(HttpRetryOptions.builder().attempts(1));
    if (properties.baseUrl() != null) {
      http.baseUrl(properties.baseUrl());
    }
    // Set in full, because the library would otherwise also read Google's own variables.
    this.google =
        Client.builder()
            .apiKey(properties.apiKey())
            .vertexAI(false)
            .httpOptions(http.build())
            .build();
    this.chat =
        ChatClient.create(
            GoogleGenAiChatModel.builder()
                .genAiClient(google)
                .options(
                    GoogleGenAiChatOptions.builder()
                        .model(properties.model())
                        .maxOutputTokens(MAX_TOKENS)
                        .build())
                .build());
  }

  /**
   * @throws NoAnswerException if there is no usable answer
   */
  Answer explain(Evidence evidence) {
    Answer answer;
    try {
      answer =
          chat.prompt()
              .system(Prompt.INSTRUCTIONS)
              .user(Prompt.about(evidence))
              .call()
              .entity(Answer.class, format -> format.useProviderStructuredOutput());
    } catch (RuntimeException e) {
      // Without the cause, because its message can quote Google's answer.
      throw new NoAnswerException(describe(e));
    }
    if (answer == null || !answer.isUsable()) {
      throw new NoAnswerException("the answer can't be used");
    }
    return answer;
  }

  private static String describe(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ApiException refused) {
        return "Google answered " + refused.code();
      }
      if (cause instanceof IOException) {
        return "no answer in time, or no connection";
      }
    }
    return "the answer can't be used (" + failure.getClass().getSimpleName() + ")";
  }

  @Override
  public void close() {
    google.close();
  }
}
