package genomebrowser.db.catalog

sealed trait RegistrationResult

object RegistrationResult {
  final case class Registered(newAssembly: Boolean, isDefault: Boolean, sequenceCount: Int) extends RegistrationResult
  case object AlreadyRegistered extends RegistrationResult
  final case class Conflict(reason: RegistrationConflict) extends RegistrationResult
}
