package genomebrowser.api.handlers

import cats.Functor
import cats.syntax.all.*
import genomebrowser.api.catalog.CatalogMapping
import genomebrowser.api.generated.catalog.CatalogHandler
import genomebrowser.api.generated.catalog.CatalogResource.ListAssembliesResponse
import genomebrowser.db.catalog.CatalogRepository

final class CatalogHandlerImpl[F[_]: Functor](repo: CatalogRepository[F]) extends CatalogHandler[F] {
  override def listAssemblies(respond: ListAssembliesResponse.type)(): F[ListAssembliesResponse] =
    repo.listAssemblies.map(as => respond.Ok(CatalogMapping.assemblyList(as)))
}
