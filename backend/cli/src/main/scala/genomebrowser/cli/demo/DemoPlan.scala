package genomebrowser.cli.demo

import genomebrowser.domain.DisplayCoordinates
import genomebrowser.domain.annotation.{AnnotationIndex, ExonHost}
import genomebrowser.domain.catalog.{Accession, AnnotationSet, Assembly}
import genomebrowser.domain.comments.{CommentBody, CommentId, FeatureResolution, NewThread, Revision, ThreadId}

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import scala.concurrent.duration.{Duration, FiniteDuration}
import scala.util.matching.Regex

/** One thread, fully specified. Times are offsets from the seeding base, not instants. */
final case class PlannedThread(
    scenario: String,
    title: String,
    locus: String,
    request: NewThread,
    author: PersonKey,
    at: FiniteDuration,
    events: List[PlannedEvent],
    featureLabel: Option[String]
)

sealed trait PlannedEvent {
  def at: FiniteDuration
}

object PlannedEvent {
  final case class Reply(id: CommentId, by: PersonKey, body: CommentBody, at: FiniteDuration) extends PlannedEvent

  /** `revision` is the revision this edit creates; the comment must be at `revision - 1` before it. */
  final case class Edit(target: CommentRef, by: PersonKey, revision: Revision, body: CommentBody, at: FiniteDuration)
      extends PlannedEvent

  /** By the comment's author. */
  final case class Delete(target: CommentRef, by: PersonKey, at: FiniteDuration) extends PlannedEvent
  final case class Hide(target: CommentRef, at: FiniteDuration) extends PlannedEvent
  final case class DeleteAccount(person: PersonKey, at: FiniteDuration) extends PlannedEvent
}

final case class DemoPlan(
    assembly: Assembly,
    set: AnnotationSet,
    threads: List[PlannedThread],
    skipped: List[(String, String)]
)

object DemoPlan {

  private val IdPrefix = "genome-browser/seed-demo/v1"
  private val NcbiGene = "https://www.ncbi.nlm.nih.gov/gene/"
  private val VectorBase = "https://vectorbase.org/"
  private val MaxNewCommentsPerPerson = 10
  private val Placeholder: Regex = """\{([A-Za-z_]+)\}""".r
  private val Link: Regex = """\]\(([^)]*)\)""".r
  private val Url: Regex = """[A-Za-z][A-Za-z0-9+.-]*://[^\s)>\]"'<]*""".r
  private val VariantSuffix: Regex = """(?i),?\s*transcript variant.*$""".r

  def threadId(accession: Accession, scenario: String): ThreadId =
    ThreadId(uuid(s"$IdPrefix/${accession.value}/$scenario"))

  def commentId(accession: Accession, scenario: String, reply: String): CommentId =
    CommentId(uuid(s"$IdPrefix/${accession.value}/$scenario/$reply"))

  private def uuid(name: String): UUID = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8))

  def build(assembly: Assembly, index: AnnotationIndex): Either[List[String], DemoPlan] =
    build(assembly, index, DemoScript.scenarios, DemoScript.people)

  /** Pure. Picks genes, renders placeholders and validates bodies and requests. `Left` lists script errors (bugs in the
    * script, or an assembly without a default annotation set), never data that merely lacks a good gene: that scenario
    * is skipped and reported in `skipped`.
    */
  def build(
      assembly: Assembly,
      index: AnnotationIndex,
      scenarios: List[Scenario],
      people: List[DemoPerson]
  ): Either[List[String], DemoPlan] =
    assembly.defaultSet.toRight(List(s"${assembly.accession.value} has no default annotation set")).flatMap { set =>
      val scriptErrors = checkScript(scenarios, people)
      val (picks, skipped) = GenePicker.pick(scenarios, index, assembly)
      val planned = scenarios.flatMap(s => picks.get(s.key).map(h => planThread(assembly, index, set, s, h)))
      val errors = scriptErrors ++ planned.flatMap(_.left.getOrElse(Nil))
      if (errors.nonEmpty) Left(errors)
      else Right(DemoPlan(assembly, set, planned.flatMap(_.toOption), skipped))
    }

  private val KeyPattern: Regex = "^[a-z0-9-]+$".r

  private def checkScript(scenarios: List[Scenario], people: List[DemoPerson]): List[String] = {
    val keys = people.map(_.key).toSet
    val duplicates =
      scenarios.groupBy(_.key).collect { case (k, v) if v.size > 1 => s"duplicate scenario key $k" }.toList
    val unknown = scenarios.flatMap(s => actors(s).map(s.key -> _)).collect {
      case (k, p) if !keys.contains(p) => s"scenario $k: unknown person ${p.value}"
    }
    val counts = scenarios.flatMap(authors).groupBy(identity).collect {
      case (p, posts) if posts.size > MaxNewCommentsPerPerson =>
        s"${p.value} writes ${posts.size} new comments, more than $MaxNewCommentsPerPerson"
    }
    val shapes = scenarios.zipWithIndex.flatMap { case (s, i) =>
      shape(s, scenarios.take(i).map(_.key).toSet).map(e => s"scenario ${s.key}: $e")
    }
    val replays =
      if (shapes.nonEmpty) Nil
      else
        scenarios
          .foldLeft((List.empty[String], Set.empty[PersonKey])) { case ((errors, gone), s) =>
            events(s) match {
              case Left(es)   => (errors ++ es.map(e => s"scenario ${s.key}: $e"), gone)
              case Right(evs) =>
                val (es, after) = simulate(s, evs, gone)
                (errors ++ es.map(e => s"scenario ${s.key}: $e"), after)
            }
          }
          ._1
    duplicates ++ unknown ++ counts ++ shapes ++ replays
  }

  private def authors(s: Scenario): List[PersonKey] =
    s.opener.by :: s.steps.collect { case Step.Reply(_, post) => post.by }

  private def actors(s: Scenario): List[PersonKey] =
    authors(s) ++ s.steps.collect { case Step.DeleteAccount(p, _) => p }

  private def shape(s: Scenario, earlier: Set[String]): List[String] = {
    val replyKeys = s.steps.collect { case Step.Reply(k, _) => k }
    val keyErrors = (s.key :: replyKeys).filterNot(KeyPattern.matches).map(k => s"key '$k' must match [a-z0-9-]+")
    val duplicateKeys = replyKeys.groupBy(identity).collect { case (k, v) if v.size > 1 => s"duplicate reply key $k" }
    val sameGene = s.query.sameGeneAs.filterNot(earlier.contains).map(k => s"sameGeneAs $k is not an earlier scenario")
    val stepTimes = s.opener.at :: s.steps.map(_.at)
    val stepOrder =
      stepTimes.zip(stepTimes.drop(1)).collect { case (a, b) if b <= a => s"steps are not in time order at $b" }
    def editOrder(post: Post): List[String] = {
      val times = post.at :: post.edits.map(_._1)
      times.zip(times.drop(1)).collect { case (a, b) if b <= a => s"edit times are not ascending after post time $a" }
    }
    val editErrors = editOrder(s.opener) ++ s.steps.collect { case Step.Reply(_, post) => editOrder(post) }.flatten
    keyErrors ++ duplicateKeys ++ sameGene ++ stepOrder ++ editErrors
  }

  private def planThread(
      assembly: Assembly,
      index: AnnotationIndex,
      set: AnnotationSet,
      s: Scenario,
      host: ExonHost
  ): Either[List[String], PlannedThread] = {
    def err(message: String): List[String] = List(s"scenario ${s.key}: $message")
    for {
      length <- assembly.sequences
        .find(_.name == host.sequence)
        .map(_.length)
        .toRight(err(s"sequence ${host.sequence.value} is not in the catalog"))
      span <- Target.span(s.target, host, length).toRight(err("the target has no span on the picked transcript"))
      seqLabel = assembly.sequences.find(_.name == host.sequence).flatMap(_.aliases.headOption).getOrElse(host.sequence)
      locus = s"${seqLabel.value}:${DisplayCoordinates.format(span)}"
      gene = host.gene.map(_.name).getOrElse(host.name)
      values = placeholders(host, gene, locus, seqLabel.value, s.target)
      render = (text: String) => renderText(text, values).left.map(es => es.map(e => s"scenario ${s.key}: $e"))
      body = (text: String) =>
        render(text).flatMap(t => CommentBody.from(t).left.map(e => err(s"invalid body: ${e.message}")))
      title <- render(s.title)
      openerBody <- body(s.opener.text)
      request <- NewThread
        .from(
          threadId(assembly.accession, s.key).value,
          assembly.accession.value,
          host.sequence.value,
          span.start,
          span.end,
          openerBody.value,
          Target.claim(s.target, host, set.id)
        )
        .left
        .map(es => err(s"invalid request: ${es.map(_.message).mkString("; ")}"))
      feature <- request.feature match {
        case None        => Right(None)
        case Some(claim) =>
          FeatureResolution
            .resolve(index, claim, host.sequence, span)
            .map(c => Some(c.label))
            .left
            .map(m => err(s"feature claim does not resolve: ${m.message}"))
      }
      events <- planEvents(assembly.accession, s, body)
    } yield PlannedThread(s.key, title, locus, request, s.opener.by, s.opener.at, events, feature)
  }

  private def placeholders(
      host: ExonHost,
      gene: String,
      locus: String,
      seq: String,
      target: Target
  ): Map[String, Option[String]] = {
    val product = host.product.map(p => VariantSuffix.replaceFirstIn(p, "").strip).filter(_.nonEmpty).getOrElse(gene)
    val ncbi = host.gene.flatMap(_.geneDbId) match {
      case Some(id) => NcbiGene + id
      case None     => s"$NcbiGene?term=${URLEncoder.encode(gene, StandardCharsets.UTF_8)}"
    }
    Map(
      "gene" -> Some(gene),
      "product" -> Some(product),
      "transcript" -> Some(host.name),
      "exons" -> Some(host.exons.size.toString),
      "exon" -> Target.exonNumber(target).map(_.toString),
      "seq" -> Some(seq),
      "locus" -> Some(locus),
      "ncbi" -> Some(ncbi)
    )
  }

  private def renderText(text: String, values: Map[String, Option[String]]): Either[List[String], String] = {
    val names = Placeholder.findAllMatchIn(text).map(_.group(1)).toList.distinct
    val errors = names.flatMap { n =>
      values.get(n) match {
        case None          => Some(s"unknown placeholder {$n}")
        case Some(None)    => Some(s"placeholder {$n} does not apply to this target")
        case Some(Some(_)) => None
      }
    }
    if (errors.nonEmpty) Left(errors)
    else {
      val rendered = Placeholder.replaceAllIn(text, m => Regex.quoteReplacement(values(m.group(1)).get))
      val targets = Link.findAllMatchIn(rendered).map(_.group(1)).toList ++ Url.findAllIn(rendered).toList
      val bad = targets.filterNot(allowedLink).distinct
      Either.cond(bad.isEmpty, rendered, bad.map(l => s"link not allowed: $l"))
    }
  }

  private def allowedLink(url: String): Boolean = url == VectorBase || url.startsWith(NcbiGene)

  private sealed trait Ev {
    def at: FiniteDuration
  }

  private object Ev {
    final case class Reply(key: String, by: PersonKey, text: String, at: FiniteDuration) extends Ev
    final case class Edit(ref: CommentRef, by: PersonKey, text: String, revision: Revision, at: FiniteDuration)
        extends Ev
    final case class Delete(ref: CommentRef, by: PersonKey, at: FiniteDuration) extends Ev
    final case class Hide(ref: CommentRef, at: FiniteDuration) extends Ev
    final case class Gone(person: PersonKey, at: FiniteDuration) extends Ev
  }

  /** The scenario's steps and edits as one list in time order. */
  private def events(s: Scenario): Either[List[String], List[Ev]] = {
    def edits(ref: CommentRef, post: Post): List[Ev] =
      post.edits.zip(Iterator.iterate(Revision.First.next)(_.next).take(post.edits.size).toList).map {
        case ((when, text), r) =>
          Ev.Edit(ref, post.by, text, r, when)
      }
    val fromSteps: List[Either[String, List[Ev]]] = s.steps.map {
      case Step.Reply(key, post) =>
        Right(Ev.Reply(key, post.by, post.text, post.at) :: edits(CommentRef.ReplyRef(key), post))
      case Step.DeleteComment(target, when) =>
        authorOf(s, target).map(by => List(Ev.Delete(target, by, when))).toRight("delete of an unknown comment")
      case Step.Hide(target, when)          => Right(List(Ev.Hide(target, when)))
      case Step.DeleteAccount(person, when) => Right(List(Ev.Gone(person, when)))
    }
    val errors = fromSteps.collect { case Left(e) => e }
    if (errors.nonEmpty) Left(errors)
    else Right((edits(CommentRef.Opener, s.opener) ++ fromSteps.flatMap(_.toOption.toList.flatten)).sortBy(_.at))
  }

  private def authorOf(s: Scenario, ref: CommentRef): Option[PersonKey] = ref match {
    case CommentRef.Opener        => Some(s.opener.by)
    case CommentRef.ReplyRef(key) => s.steps.collectFirst { case Step.Reply(`key`, post) => post.by }
  }

  private def planEvents(
      accession: Accession,
      s: Scenario,
      body: String => Either[List[String], CommentBody]
  ): Either[List[String], List[PlannedEvent]] =
    events(s).left.map(_.map(e => s"scenario ${s.key}: $e")).flatMap { evs =>
      val planned = evs.map[Either[List[String], PlannedEvent]] {
        case Ev.Reply(key, by, text, at) =>
          body(text).map(PlannedEvent.Reply(commentId(accession, s.key, key), by, _, at))
        case Ev.Edit(ref, by, text, revision, at) => body(text).map(PlannedEvent.Edit(ref, by, revision, _, at))
        case Ev.Delete(ref, by, at)               => Right(PlannedEvent.Delete(ref, by, at))
        case Ev.Hide(ref, at)                     => Right(PlannedEvent.Hide(ref, at))
        case Ev.Gone(person, at)                  => Right(PlannedEvent.DeleteAccount(person, at))
      }
      val errors = planned.flatMap(_.left.getOrElse(Nil))
      if (errors.nonEmpty) Left(errors.distinct) else Right(planned.flatMap(_.toOption))
    }

  private sealed trait State
  private case object Visible extends State
  private case object Hidden extends State
  private case object Deleted extends State

  /** Replays the events in order. Reports times that do not strictly increase or leave the script's span, replies to a
    * thread with no visible comment, edits, deletes and hides of comments that are not visible, and any action by a
    * person whose account is already deleted (in this or an earlier scenario). `gone` carries those people across
    * scenarios in script order. The author of an edit or delete is the comment's author by construction.
    */
  private def simulate(s: Scenario, evs: List[Ev], goneBefore: Set[PersonKey]): (List[String], Set[PersonKey]) = {
    val times = s.opener.at :: evs.map(_.at)
    val timeErrors =
      times.zip(times.drop(1)).collect { case (a, b) if b <= a => s"times do not increase at $b" } ++
        times.filter(t => t < Duration.Zero || t >= DemoScript.Span).map(t => s"time $t is outside the span")
    val openerGone =
      if (goneBefore.contains(s.opener.by)) List(s"${s.opener.by.value} opens a thread after deleting their account")
      else Nil
    val start = (Map[CommentRef, State](CommentRef.Opener -> Visible), goneBefore, openerGone)
    val (_, gone, errors) = evs.foldLeft(start) { case ((states, gone, errors), ev) =>
      def visible(ref: CommentRef): Boolean = states.get(ref).contains(Visible)
      def actor(by: PersonKey): List[String] =
        if (gone.contains(by)) List(s"${by.value} acts after deleting their account") else Nil
      def target(ref: CommentRef, what: String): List[String] =
        if (visible(ref)) Nil else List(s"$what of a comment that is not visible")
      ev match {
        case Ev.Reply(key, by, _, _) =>
          val none =
            if (states.values.exists(_ == Visible)) Nil else List(s"reply $key to a thread with no visible comment")
          (states.updated(CommentRef.ReplyRef(key), Visible), gone, errors ++ actor(by) ++ none)
        case Ev.Edit(ref, by, _, _, _) => (states, gone, errors ++ actor(by) ++ target(ref, "edit"))
        case Ev.Delete(ref, by, _) => (states.updated(ref, Deleted), gone, errors ++ actor(by) ++ target(ref, "delete"))
        case Ev.Hide(ref, _)       => (states.updated(ref, Hidden), gone, errors ++ target(ref, "hide"))
        case Ev.Gone(p, _)         =>
          val again = if (gone.contains(p)) List(s"${p.value} deletes their account twice") else Nil
          (states, gone + p, errors ++ again)
      }
    }
    ((timeErrors ++ errors).distinct, gone)
  }
}
