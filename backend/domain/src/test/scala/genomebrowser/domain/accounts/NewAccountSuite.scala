package genomebrowser.domain.accounts

import munit.FunSuite

class NewAccountSuite extends FunSuite {
  private val token = "A" * 43

  test("valid input builds an account with normalised fields") {
    val r = NewAccount.from(token, " Ann@Example.ORG ", " Ann ", "correct horse battery", acceptTerms = true)
    val a = r.fold(e => fail(e.toString), identity)
    assertEquals(a.email.value, "ann@example.org")
    assertEquals(a.displayName.value, "Ann")
    assertEquals(a.invite.value, token)
  }

  test("acceptTerms = false gives TermsNotAccepted") {
    val r = NewAccount.from(token, "a@example.org", "Ann", "correct horse battery", acceptTerms = false)
    assertEquals(r.left.toOption, Some(List(AccountError.TermsNotAccepted)))
  }

  test("every failing field is reported, in field order") {
    val r = NewAccount.from("short", "no-at-sign", "", "tiny", acceptTerms = false)
    val errors = r.left.getOrElse(fail("expected Left"))
    assertEquals(errors.size, 5)
    assertEquals(errors.head, AccountError.InvalidToken)
    assertEquals(errors(1), AccountError.InvalidEmail)
    assert(errors(2).isInstanceOf[AccountError.InvalidDisplayName])
    assertEquals(errors(3), AccountError.PasswordTooShort)
    assertEquals(errors(4), AccountError.TermsNotAccepted)
  }
}
