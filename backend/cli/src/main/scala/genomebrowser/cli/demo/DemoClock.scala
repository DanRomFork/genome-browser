package genomebrowser.cli.demo

import cats.effect.{IO, Ref}

import java.time.Instant
import java.time.temporal.ChronoUnit

/** The `now` of every service during seeding: the seeder moves it to each event's time before running the event. */
final class DemoClock private (ref: Ref[IO, Instant]) {
  def now: IO[Instant] = ref.get

  def set(at: Instant): IO[Unit] = ref.set(at.truncatedTo(ChronoUnit.MICROS))
}

object DemoClock {
  def at(start: Instant): IO[DemoClock] =
    Ref.of[IO, Instant](start.truncatedTo(ChronoUnit.MICROS)).map(new DemoClock(_))
}
