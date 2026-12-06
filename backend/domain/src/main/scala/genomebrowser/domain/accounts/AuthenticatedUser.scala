package genomebrowser.domain.accounts

final case class AuthenticatedUser(user: User, session: TokenHash)
