package genomebrowser.api.contract

import cats.effect.IO
import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.{Request as VRequest, SimpleRequest, SimpleResponse}
import com.atlassian.oai.validator.report.{LevelResolver, ValidationReport}
import fs2.Chunk
import org.http4s.{HttpApp, Request, Response}

import scala.io.Source
import scala.jdk.CollectionConverters.*

object ContractValidator {
  private lazy val validator: OpenApiInteractionValidator = {
    val src = Source.fromResource("openapi.yaml")("UTF-8")
    try
      OpenApiInteractionValidator
        .createForInlineApiSpecification(src.mkString)
        // withLevelResolver replaces the library default, which ignores unexpected query parameters; keep that.
        // 401 tests deliberately omit the session cookie, which the library reports as a missing security
        // parameter; ignore only that. Every other security check, and all other request and response
        // validation, still applies.
        .withLevelResolver(
          LevelResolver
            .create()
            .withLevel("validation.request.parameter.query.unexpected", ValidationReport.Level.IGNORE)
            .withLevel("validation.request.security.missing", ValidationReport.Level.IGNORE)
            .build()
        )
        .build()
    finally src.close()
  }

  def validate(req: Request[IO], reqBody: String, resp: Response[IO], respBody: String): ValidationReport = {
    val rb = new SimpleRequest.Builder(VRequest.Method.valueOf(req.method.name), req.uri.path.renderString)
    req.uri.query.multiParams.foreach { case (k, vs) => rb.withQueryParam(k, vs.asJava) }
    req.headers.headers.foreach(h => rb.withHeader(h.name.toString, h.value))
    if (reqBody.nonEmpty) rb.withBody(reqBody)
    val sb = SimpleResponse.Builder.status(resp.status.code)
    resp.headers.headers.foreach(h => sb.withHeader(h.name.toString, h.value))
    if (respBody.nonEmpty) sb.withBody(respBody)
    validator.validate(rb.build(), sb.build())
  }

  def validating(app: HttpApp[IO]): HttpApp[IO] = HttpApp[IO] { req =>
    for {
      reqBody <- req.bodyText.compile.string
      resp <- app.run(req.withBodyStream(fs2.Stream.chunk(Chunk.array(reqBody.getBytes("UTF-8")))))
      respBytes <- resp.body.compile.to(Array)
      respBody = new String(respBytes, "UTF-8")
      report = validate(req, reqBody, resp, respBody)
      // The library skips body validation when there is no Content-Type, so require one for any body.
      missingContentType = respBytes.nonEmpty && resp.contentType.isEmpty
      _ <- IO.raiseWhen(missingContentType)(
        new AssertionError(s"Contract violation for ${req.method} ${req.uri}:\nresponse has a body but no Content-Type")
      )
      _ <- IO.raiseWhen(report.hasErrors)(
        new AssertionError(
          s"Contract violation for ${req.method} ${req.uri}:\n" + report.getMessages.asScala.mkString("\n")
        )
      )
    } yield resp.withBodyStream(fs2.Stream.chunk(Chunk.array(respBytes)))
  }
}
