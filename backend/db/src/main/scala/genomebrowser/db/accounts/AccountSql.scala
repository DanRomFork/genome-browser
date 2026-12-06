package genomebrowser.db.accounts

import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant

private[db] object AccountSql {
  // The personal columns are nullable (deleted users); the queries filter them out, but the types still say so.
  final case class LoginRow(
      id: Long,
      email: Option[String],
      displayName: Option[String],
      passwordHash: Option[String],
      createdAt: Instant
  )
  final case class InviteRow(id: Long, email: String, expiresAt: Instant, usedAt: Option[Instant])
  final case class SessionRow(
      userId: Long,
      email: Option[String],
      displayName: Option[String],
      createdAt: Instant,
      lastUsedAt: Instant
  )

  // users
  def insertUser(
      email: String,
      displayName: String,
      passwordHash: String,
      termsVersion: String,
      now: Instant
  ): Update0 =
    sql"""INSERT INTO app_user (email, display_name, password_hash, status, terms_version, terms_accepted_at, created_at)
          VALUES ($email, $displayName, $passwordHash, 'active', $termsVersion, $now, $now)""".update

  def activeUserByEmail(email: String): Query0[LoginRow] =
    sql"""SELECT id, email, display_name, password_hash, created_at FROM app_user
          WHERE email = $email AND status = 'active'""".query[LoginRow]

  // Row lock: serialises concurrent changes for one user (reset-link creation).
  def lockActiveUserByEmail(email: String): Query0[LoginRow] =
    sql"""SELECT id, email, display_name, password_hash, created_at FROM app_user
          WHERE email = $email AND status = 'active' FOR UPDATE""".query[LoginRow]

  // Row lock: serialises password writes for one user against each other and against the login rehash.
  def lockActiveUserById(userId: Long): Query0[Long] =
    sql"SELECT id FROM app_user WHERE id = $userId AND status = 'active' FOR UPDATE".query[Long]

  // Same row lock, also returning the stored hash so a login can tell that the password changed since it verified.
  def lockActiveUserHash(userId: Long): Query0[Option[String]] =
    sql"SELECT password_hash FROM app_user WHERE id = $userId AND status = 'active' FOR UPDATE".query[Option[String]]

  def updatePasswordHash(userId: Long, newHash: String): Update0 =
    sql"UPDATE app_user SET password_hash = $newHash WHERE id = $userId AND status = 'active'".update

  // Invites the user redeemed, and any still addressed to the email (a later sign-up must start from a new invite).
  def deleteInvitesFor(userId: Long, email: String): Update0 =
    sql"DELETE FROM invite WHERE used_by = $userId OR email = $email".update

  // Keeps id, created_at and the terms record; the V2 trigger makes the row final afterwards.
  def anonymiseUser(userId: Long, now: Instant): Update0 =
    sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL, status = 'deleted', deleted_at = $now
          WHERE id = $userId AND status = 'active'""".update

  def emailInUse(email: String): Query0[Boolean] =
    sql"SELECT EXISTS (SELECT 1 FROM app_user WHERE email = $email)".query[Boolean]

  // Conditional on the hash that was verified, so a concurrent password change is never overwritten.
  def rehashPassword(userId: Long, expectedOld: String, newHash: String): Update0 =
    sql"""UPDATE app_user SET password_hash = $newHash
          WHERE id = $userId AND status = 'active' AND password_hash = $expectedOld""".update

  // invites
  def insertInvite(tokenHash: Array[Byte], email: String, now: Instant, expiresAt: Instant): Update0 =
    sql"INSERT INTO invite (token_hash, email, created_at, expires_at) VALUES ($tokenHash, $email, $now, $expiresAt)".update

  def lockInvite(tokenHash: Array[Byte]): Query0[InviteRow] =
    sql"SELECT id, email, expires_at, used_at FROM invite WHERE token_hash = $tokenHash FOR UPDATE".query[InviteRow]

  def markInviteUsed(inviteId: Long, now: Instant, userId: Long): Update0 =
    sql"UPDATE invite SET used_at = $now, used_by = $userId WHERE id = $inviteId".update

  final case class UserListRow(
      id: Long,
      status: String,
      email: Option[String],
      displayName: Option[String],
      createdAt: Instant,
      lastSeenAt: Option[Instant]
  )

  def listUsers: Query0[UserListRow] =
    sql"""SELECT u.id, u.status, u.email, u.display_name, u.created_at, max(s.last_used_at)
          FROM app_user u LEFT JOIN session s ON s.user_id = u.id
          GROUP BY u.id ORDER BY u.id""".query[UserListRow]

  // password resets
  def deleteUnusedResets(userId: Long): Update0 =
    sql"DELETE FROM password_reset WHERE user_id = $userId AND used_at IS NULL".update

  def deleteResetsOf(userId: Long): Update0 =
    sql"DELETE FROM password_reset WHERE user_id = $userId".update

  final case class ResetRow(id: Long, userId: Long, email: Option[String], expiresAt: Instant, usedAt: Option[Instant])

  // Unlocked: only finds whose locks to take first (lock order: login key, user row, reset row).
  def resetOwner(tokenHash: Array[Byte]): Query0[(Long, Option[String])] =
    sql"""SELECT r.user_id, u.email
          FROM password_reset r JOIN app_user u ON u.id = r.user_id AND u.status = 'active'
          WHERE r.token_hash = $tokenHash""".query[(Long, Option[String])]

  // Joined to an active user, so the token of a deleted user is simply not found.
  def lockReset(tokenHash: Array[Byte]): Query0[ResetRow] =
    sql"""SELECT r.id, r.user_id, u.email, r.expires_at, r.used_at
          FROM password_reset r JOIN app_user u ON u.id = r.user_id AND u.status = 'active'
          WHERE r.token_hash = $tokenHash FOR UPDATE OF r""".query[ResetRow]

  def markResetUsed(resetId: Long, now: Instant): Update0 =
    sql"UPDATE password_reset SET used_at = $now WHERE id = $resetId".update

  def insertReset(tokenHash: Array[Byte], userId: Long, now: Instant, expiresAt: Instant): Update0 =
    sql"INSERT INTO password_reset (token_hash, user_id, created_at, expires_at) VALUES ($tokenHash, $userId, $now, $expiresAt)".update

  // sessions
  // Written as INSERT ... SELECT so that a user deleted meanwhile gets no session (0 rows).
  def insertSession(idHash: Array[Byte], userId: Long, now: Instant, expiresAt: Instant): Update0 =
    sql"""INSERT INTO session (id_hash, user_id, created_at, last_used_at, expires_at)
          SELECT $idHash::bytea, id, $now::timestamptz, $now::timestamptz, $expiresAt::timestamptz
          FROM app_user WHERE id = $userId AND status = 'active'""".update

  def deleteSessionsOf(userId: Long): Update0 =
    sql"DELETE FROM session WHERE user_id = $userId".update

  def deleteOtherSessions(userId: Long, keep: Array[Byte]): Update0 =
    sql"DELETE FROM session WHERE user_id = $userId AND id_hash <> $keep".update

  def sessionUser(idHash: Array[Byte], now: Instant): Query0[SessionRow] =
    sql"""SELECT u.id, u.email, u.display_name, u.created_at, s.last_used_at
          FROM session s JOIN app_user u ON u.id = s.user_id
          WHERE s.id_hash = $idHash AND s.expires_at > $now AND u.status = 'active'""".query[SessionRow]

  def touchSession(idHash: Array[Byte], now: Instant, expiresAt: Instant): Update0 =
    sql"UPDATE session SET last_used_at = $now, expires_at = $expiresAt WHERE id_hash = $idHash".update

  def deleteSession(idHash: Array[Byte]): Update0 =
    sql"DELETE FROM session WHERE id_hash = $idHash".update

  def deleteExpiredSessions(now: Instant): Update0 =
    sql"""DELETE FROM session WHERE id_hash IN (
            SELECT id_hash FROM session WHERE expires_at <= $now FOR UPDATE SKIP LOCKED)""".update

  def sessionExists(idHash: Array[Byte], userId: Long): Query0[Boolean] =
    sql"SELECT EXISTS (SELECT 1 FROM session WHERE id_hash = $idHash AND user_id = $userId)".query[Boolean]

  // login failures
  // Serialises attempts per key for the rest of the transaction; one row so doobie can check it.
  def lockLoginKey(key: String): Query0[Boolean] =
    sql"SELECT true FROM pg_advisory_xact_lock(hashtextextended($key, 0))".query[Boolean]

  // SKIP LOCKED: never waits on a row another transaction holds, so the global prunes cannot deadlock.
  // (deleteExpiredSessions above does the same.)
  def pruneLoginFailures(before: Instant): Update0 =
    sql"""DELETE FROM login_failure WHERE ctid IN (
            SELECT ctid FROM login_failure WHERE attempted_at <= $before FOR UPDATE SKIP LOCKED)""".update

  def loginFailuresSince(key: String, after: Instant): Query0[Instant] =
    sql"SELECT attempted_at FROM login_failure WHERE email_key = $key AND attempted_at > $after ORDER BY attempted_at"
      .query[Instant]

  def insertLoginFailure(key: String, now: Instant): Update0 =
    sql"INSERT INTO login_failure (email_key, attempted_at) VALUES ($key, $now)".update

  def clearLoginFailures(key: String): Update0 =
    sql"DELETE FROM login_failure WHERE email_key = $key".update
}
