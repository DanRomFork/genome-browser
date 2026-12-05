package genomebrowser.api.contract

import cats.effect.IO
import genomebrowser.api.generated.catalog.CatalogResource.{GetJBrowseConfigResponse, ListAssembliesResponse}
import genomebrowser.api.generated.catalog.{CatalogHandler, CatalogResource}
import genomebrowser.api.generated.definitions.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.http4s.implicits.*

import java.time.OffsetDateTime

class ContractValidatorSuite extends CatsEffectSuite {
  private def assembly(accession: String, taxonId: Int = 900000): Assembly =
    Assembly(
      accession,
      "spike",
      "NCBI RefSeq",
      Organism("Spikeus testensis", taxonId),
      Vector(Sequence("NC_000001.1", 5000L, Vector("1"))),
      Vector(
        AnnotationSet(
          "ncbi-refseq-test1",
          "NCBI RefSeq",
          "TEST1",
          true,
          OffsetDateTime.parse("2026-12-05T10:00:00Z")
        )
      )
    )

  private def handler(a: Assembly): CatalogHandler[IO] = new CatalogHandler[IO] {
    override def listAssemblies(respond: ListAssembliesResponse.type)(): IO[ListAssembliesResponse] =
      IO.pure(respond.Ok(AssemblyList(Vector(a))))

    override def getJBrowseConfig(respond: GetJBrowseConfigResponse.type)(asm: String): IO[GetJBrowseConfigResponse] =
      IO.raiseError(new UnsupportedOperationException("not used by the validator self-test"))
  }

  private def app(a: Assembly) =
    ContractValidator.validating(new CatalogResource[IO]().routes(handler(a)).orNotFound)

  private def get(a: Assembly, path: Uri) = app(a).run(Request[IO](Method.GET, path)).attempt

  private def violation(result: Either[Throwable, Response[IO]]): String = result match {
    case Left(e: AssertionError) => e.getMessage
    case other                   => fail(s"expected a contract violation, got $other")
  }

  test("a valid response passes and its body is still readable") {
    app(assembly("GCF_000000001.1")).run(Request[IO](Method.GET, uri"/api/v1/assemblies")).flatMap { r =>
      r.as[String].map { body =>
        assertEquals(r.status, Status.Ok)
        assert(body.contains("is_default"), body)
      }
    }
  }

  test("a bad accession fails and the message names the field and the regex") {
    get(assembly("bad"), uri"/api/v1/assemblies").map(r =>
      assert(violation(r).contains("/accession") && violation(r).contains("does not match"), r.toString)
    )
  }

  test("a taxon id below the schema minimum fails") {
    get(assembly("GCF_000000001.1", taxonId = 0), uri"/api/v1/assemblies").map(r => violation(r))
  }

  test("an undocumented path fails") {
    get(assembly("GCF_000000001.1"), uri"/api/v1/nope").map(r => violation(r))
  }

  test("a documented path without the /api/v1 base path fails") {
    get(assembly("GCF_000000001.1"), uri"/assemblies").map(r => violation(r))
  }

  test("an undocumented method on a documented path fails") {
    app(assembly("GCF_000000001.1"))
      .run(Request[IO](Method.DELETE, uri"/api/v1/assemblies"))
      .attempt
      .map(r => violation(r))
  }

  test("the failure message names the method and path") {
    get(assembly("bad"), uri"/api/v1/assemblies").map { r =>
      val msg = violation(r)
      assert(msg.contains("GET") && msg.contains("/api/v1/assemblies"), msg)
    }
  }

  // Raw responses, to prove the validator is not silent about the quiet failure modes.
  private val validBody =
    """{"assemblies":[{"accession":"GCF_000000001.1","name":"spike","source":"NCBI RefSeq",""" +
      """"organism":{"scientific_name":"S t","taxon_id":900000},""" +
      """"sequences":[{"name":"NC_000001.1","length":5000,"aliases":["1"]}],""" +
      """"annotation_sets":[{"id":"ncbi-refseq-test1","source":"NCBI RefSeq","release":"TEST1",""" +
      """"is_default":true,"imported_at":"2026-12-05T10:00:00Z"}]}]}"""

  private def raw(resp: Response[IO]) = ContractValidator.validating(HttpApp[IO](_ => IO.pure(resp)))

  private def rawGet(resp: Response[IO], path: Uri = uri"/api/v1/assemblies") =
    raw(resp).run(Request[IO](Method.GET, path)).attempt

  private def jsonOk(body: String): Response[IO] =
    Response[IO](Status.Ok).withEntity(body).withContentType(`Content-Type`(MediaType.application.json))

  test("sanity: the raw valid body passes") {
    rawGet(jsonOk(validBody)).map(r => assertEquals(r.map(_.status), Right(Status.Ok)))
  }

  test("a 200 with an empty body fails") {
    rawGet(Response[IO](Status.Ok).withContentType(`Content-Type`(MediaType.application.json)))
      .map(r => violation(r))
  }

  test("a 200 with text/plain content type fails") {
    rawGet(jsonOk(validBody).withContentType(`Content-Type`(MediaType.text.plain))).map(r => violation(r))
  }

  test("a 200 with no content type fails") {
    val resp = Response[IO](Status.Ok, body = fs2.Stream.emits(validBody.getBytes("UTF-8")).covary[IO])
    assert(resp.contentType.isEmpty)
    rawGet(resp).map(r => violation(r))
  }

  test("an undocumented status fails: 500 and 404") {
    for {
      a <- rawGet(
        Response[IO](Status.InternalServerError).withEntity("""{"error":{"code":"internal","message":"x"}}""")
      )
      b <- rawGet(Response[IO](Status.NotFound).withEntity("""{"error":{"code":"not_found","message":"x"}}"""))
    } yield {
      assert(violation(a).nonEmpty)
      assert(violation(b).nonEmpty)
    }
  }

  test("an extra undocumented field in the body fails") {
    rawGet(jsonOk(validBody.replace("\"name\":\"spike\"", "\"name\":\"spike\",\"surprise\":1"))).map(r => violation(r))
  }

  test("a missing required field in the body fails") {
    rawGet(jsonOk(validBody.replace("\"source\":\"NCBI RefSeq\",\"organism\"", "\"organism\""))).map(r => violation(r))
  }

  test("request side: an unknown query parameter is ignored by the library") {
    rawGet(jsonOk(validBody), uri"/api/v1/assemblies?surprise=1").map(r =>
      assertEquals(r.map(_.status), Right(Status.Ok))
    )
  }
}
