package genomebrowser.domain

sealed trait SpanError {
  def message: String
}

object SpanError {
  final case class NegativeStart(start: Long) extends SpanError {
    def message: String = s"start must be >= 0, got $start"
  }

  final case class EmptyOrInverted(start: Long, end: Long) extends SpanError {
    def message: String = s"start must be less than end, got start=$start end=$end"
  }

  final case class BeyondSequenceEnd(end: Long, sequenceLength: Long) extends SpanError {
    def message: String = s"end $end is beyond the sequence length $sequenceLength"
  }

  final case class InvalidSequenceLength(sequenceLength: Long) extends SpanError {
    def message: String = s"sequence length must be > 0, got $sequenceLength"
  }
}
