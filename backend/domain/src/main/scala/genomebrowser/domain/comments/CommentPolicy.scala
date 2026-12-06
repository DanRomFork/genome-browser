package genomebrowser.domain.comments

import genomebrowser.domain.SlidingWindowLimit

import java.time.Duration

object CommentPolicy {
  val BodyMax: Int = 10000
  val PreviewMax: Int = 140
  val FeatureLabelMax: Int = 200
  val NewCommentLimit: SlidingWindowLimit = SlidingWindowLimit(20, Duration.ofHours(1))
  val MarkerThreadLimit: Int = 500
  val MarkerBinCount: Int = 100
  val ThreadPageSize: Int = 50
}
