package genomebrowser.domain.comments

import genomebrowser.domain.Span

object MarkerRegion {

  /** Clamps the requested region to `[0, length)`. None when nothing is left. */
  def clamp(start: Long, end: Long, length: Long): Either[CommentError.InvertedRegion.type, Option[Span]] =
    if (start > end) Left(CommentError.InvertedRegion)
    else {
      val lo = math.max(start, 0L)
      val hi = math.min(end, length)
      Right(if (lo >= hi) None else Span.from(lo, hi).toOption)
    }

  /** ceil(length / MarkerBinCount), at least 1. */
  def binWidth(region: Span): Long =
    math.max(1L, (region.length + CommentPolicy.MarkerBinCount - 1) / CommentPolicy.MarkerBinCount)

  /** Bin `index` of `width` bases from the region start, clipped to the region end. */
  def bin(region: Span, width: Long, index: Long): Span = {
    val start = region.start + index * width
    Span
      .from(start, math.min(start + width, region.end))
      .fold(error => throw new IllegalArgumentException(error.message), identity)
  }
}
