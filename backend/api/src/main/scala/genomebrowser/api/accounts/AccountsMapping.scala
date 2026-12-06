package genomebrowser.api.accounts

import genomebrowser.api.generated.definitions.Me
import genomebrowser.domain.accounts.User

import java.time.{OffsetDateTime, ZoneOffset}

object AccountsMapping {
  def me(u: User): Me = Me(u.email.value, u.displayName.value, OffsetDateTime.ofInstant(u.createdAt, ZoneOffset.UTC))
}
