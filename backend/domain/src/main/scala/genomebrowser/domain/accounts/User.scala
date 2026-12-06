package genomebrowser.domain.accounts

import java.time.Instant

final case class User(id: UserId, email: EmailAddress, displayName: DisplayName, createdAt: Instant)
