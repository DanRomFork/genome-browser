package genomebrowser.api.handlers

import cats.Applicative
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.catalog.{CatalogMapping, JBrowseConfigBuilder}
import genomebrowser.api.generated.catalog.CatalogHandler
import genomebrowser.api.generated.catalog.CatalogResource.{GetJBrowseConfigResponse, ListAssembliesResponse}
import genomebrowser.api.generated.definitions.ErrorCode
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.domain.catalog.Accession

final class CatalogHandlerImpl[F[_]: Applicative](repo: CatalogRepository[F]) extends CatalogHandler[F] {
  override def listAssemblies(respond: ListAssembliesResponse.type)(): F[ListAssembliesResponse] =
    repo.listAssemblies.map(as => respond.Ok(CatalogMapping.assemblyList(as)))

  override def getJBrowseConfig(respond: GetJBrowseConfigResponse.type)(asm: String): F[GetJBrowseConfigResponse] =
    Accession.from(asm) match {
      case Left(_)  => (respond.NotFound(notFound("No assembly with that accession")): GetJBrowseConfigResponse).pure[F]
      case Right(a) =>
        repo.findAssembly(a).map {
          case Some(found) => respond.Ok(JBrowseConfigBuilder.build(found))
          case None        => respond.NotFound(notFound(s"No assembly with accession ${a.value}"))
        }
    }

  private def notFound(message: String) = ApiErrors.body(ErrorCode.members.NotFound, message)
}
