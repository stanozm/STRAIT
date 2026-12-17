package fi.muni.cz.core.neural;

/** A client failure that can be reported for one snapshot's neural request. */
public final class NeuralApiException extends Exception {
  /** @param message reason the neural request failed */
  public NeuralApiException(String message) {
    super(message);
  }

  /**
   * @param message reason the neural request failed
   * @param cause underlying failure
   */
  public NeuralApiException(String message, Throwable cause) {
    super(message, cause);
  }
}
