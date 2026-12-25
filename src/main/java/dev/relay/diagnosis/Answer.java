package dev.relay.diagnosis;

import java.util.List;

/** What the AI says. Checked, because nothing guarantees that it follows the instructions. */
record Answer(String summary, String likelyCause, List<String> nextSteps) {

  private static final int MAX_LENGTH = 600;
  private static final int MAX_STEPS = 3;

  boolean isUsable() {
    return isUsable(summary)
        && isUsable(likelyCause)
        && nextSteps != null
        && !nextSteps.isEmpty()
        && nextSteps.size() <= MAX_STEPS
        && nextSteps.stream().allMatch(Answer::isUsable);
  }

  private static boolean isUsable(String text) {
    return text != null && !text.isBlank() && text.length() <= MAX_LENGTH;
  }
}
