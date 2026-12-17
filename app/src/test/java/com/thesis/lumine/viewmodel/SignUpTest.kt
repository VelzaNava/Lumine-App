package com.thesis.lumine.viewmodel

import com.thesis.lumine.data.model.AuthResponse
import com.thesis.lumine.data.repository.SignUpCalls
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.net.ConnectException
import java.net.SocketTimeoutException

class SignUpTest {

    private val email = "new.user@gmail.com"
    private val password = "chosen-password"
    private val server = FakeServer()
    private val signUp = SignUp(server) { _, fallback -> fallback }

    @Test
    fun aNormalSignUpSetsTheChosenPassword() = runBlocking {
        signUp.start(email, password)
        assertEquals(SignUp.Outcome.CodeSent(null), signUp.requestCode(resend = false))

        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun resendStillWorksOnceTheFirstCodeHasMadeTheAccount() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)
        val firstCode = server.latestCode(email)

        server.aMinutePasses()
        assertEquals(SignUp.Outcome.CodeSent(null), signUp.requestCode(resend = true))

        assertEquals(SignUp.Outcome.Failed("Invalid or expired code."), signUp.verify(firstCode))
        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun signingUpAgainFinishesAnAccountADroppedSignUpLeftBehind() = runBlocking {
        server.leftoverOfADroppedSignUp(email)

        signUp.start(email, password)
        assertEquals(
            SignUp.Outcome.CodeSent(
                "This email has been used to sign up before. Entering the code confirms it's yours " +
                    "and sets the password you just chose."
            ),
            signUp.requestCode(resend = false)
        )

        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun aLostAnswerToSendCodeStillOpensTheCodeScreen() = runBlocking {
        server.loseTheAnswerOfNext("sendOtp")

        signUp.start(email, password)
        assertEquals(
            SignUp.Outcome.CodeSent(
                "The connection dropped before we heard back, so your code may still be on its way. " +
                    "If it hasn't arrived in a minute, tap Resend code."
            ),
            signUp.requestCode(resend = false)
        )

        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
    }

    @Test
    fun aResendAfterALostAnswerSendsACodeThatWorks() = runBlocking {
        server.loseTheAnswerOfNext("sendOtp")
        signUp.start(email, password)
        signUp.requestCode(resend = false)

        server.aMinutePasses()
        assertEquals(SignUp.Outcome.CodeSent(null), signUp.requestCode(resend = true))

        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun sendingAgainWithinAMinuteUsesTheCodeAlreadySent() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)
        val code = server.latestCode(email)

        signUp.start(email, password)
        assertEquals(
            SignUp.Outcome.CodeSent(
                "A code was sent to this email a moment ago. Enter it here, or tap Resend code " +
                    "when the timer runs out."
            ),
            signUp.requestCode(resend = false)
        )

        assertTrue(signUp.verify(code) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun noConnectionKeepsTheFormOpenAndMakesNoAccount() = runBlocking {
        server.noConnectionForNext("sendOtp")

        signUp.start(email, password)
        assertTrue(signUp.requestCode(resend = false) is SignUp.Outcome.Failed)
        assertFalse(server.hasAccount(email))
    }

    @Test
    fun aLostAnswerToVerifyStillSignsIn() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)

        server.loseTheAnswerOfNext("verifyAndRegister")
        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
        assertEquals(password, server.passwordOf(email))
    }

    @Test
    fun aVerifyThatNeverArrivedCanBeRetriedWithTheSameCode() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)
        val code = server.latestCode(email)

        server.loseTheRequestOfNext("verifyAndRegister")
        assertEquals(SignUp.Outcome.Failed(DROPPED), signUp.verify(code))

        assertTrue(signUp.verify(code) is SignUp.Outcome.SignedIn)
    }

    @Test
    fun aCodeUsedUpByALostAnswerStillSignsIn() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)
        val code = server.latestCode(email)

        server.loseTheAnswerOfNext("verifyAndRegister")
        server.noConnectionForNext("login")
        assertEquals(SignUp.Outcome.Failed(DROPPED), signUp.verify(code))

        assertTrue(signUp.verify(code) is SignUp.Outcome.SignedIn)
    }

    @Test
    fun anAccountFinishedWithThisPasswordSignsStraightIn() = runBlocking {
        server.finishedAccount(email, password)

        signUp.start(email, password)
        assertTrue(signUp.requestCode(resend = false) is SignUp.Outcome.SignedIn)
        assertEquals(0, server.codesSent)
    }

    @Test
    fun aResetRefusingTheSamePasswordMeansTheAccountIsDone() = runBlocking {
        server.finishedAccount(email, password)
        server.noConnectionForNext("login")

        signUp.start(email, password)
        assertEquals(
            SignUp.Outcome.CodeSent(
                "This email has been used to sign up before. Entering the code confirms it's yours " +
                    "and sets the password you just chose."
            ),
            signUp.requestCode(resend = false)
        )

        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
    }

    @Test
    fun adminAccountsAreTurnedAway() = runBlocking {
        server.finishedAccount(email, "admin-password", admin = true)

        signUp.start(email, password)
        assertEquals(
            SignUp.Outcome.Failed("An account with this email already exists. Please log in instead."),
            signUp.requestCode(resend = false)
        )
        assertEquals(0, server.codesSent)
        assertEquals("admin-password", server.passwordOf(email))
    }

    @Test
    fun aWrongCodeIsReportedAndTheRightOneStillWorks() = runBlocking {
        signUp.start(email, password)
        signUp.requestCode(resend = false)

        assertEquals(SignUp.Outcome.Failed("Invalid or expired code."), signUp.verify("000000"))
        assertTrue(signUp.verify(server.latestCode(email)) is SignUp.Outcome.SignedIn)
    }

    private companion object {
        const val DROPPED = "The connection dropped before we heard back. Check your internet, " +
            "then tap Verify & Create Account again."
    }
}

/** Stands in for the real server: the same answers, plus connections that fail on request. */
private class FakeServer : SignUpCalls {

    private class Account(var password: String, val admin: Boolean = false) {
        var code: String? = null
    }

    private enum class Fault { NO_CONNECTION, REQUEST_LOST, ANSWER_LOST }

    private val accounts = mutableMapOf<String, Account>()
    private val faults = mutableMapOf<String, Fault>()
    private var nextCode = 123456
    private var nextPassword = 1
    private val codeThisMinute = mutableSetOf<String>()

    var codesSent = 0
        private set

    fun noConnectionForNext(call: String) {
        faults[call] = Fault.NO_CONNECTION
    }

    fun loseTheRequestOfNext(call: String) {
        faults[call] = Fault.REQUEST_LOST
    }

    fun loseTheAnswerOfNext(call: String) {
        faults[call] = Fault.ANSWER_LOST
    }

    fun aMinutePasses() = codeThisMinute.clear()

    /** An account made by a sign-up that never got to set its password. */
    fun leftoverOfADroppedSignUp(email: String) {
        accounts[email] = Account(unknownPassword()).also { it.code = (nextCode++).toString() }
    }

    fun finishedAccount(email: String, password: String, admin: Boolean = false) {
        accounts[email] = Account(password, admin)
    }

    fun hasAccount(email: String) = accounts.containsKey(email)

    fun passwordOf(email: String) = accounts.getValue(email).password

    fun latestCode(email: String) = accounts.getValue(email).code ?: error("no code waiting")

    override suspend fun sendOtp(email: String): Response<Map<String, String>> = call("sendOtp") {
        if (accounts.containsKey(email)) {
            failure(409)
        } else {
            accounts[email] = Account(unknownPassword()).also { emailCode(email, it) }
            success(mapOf("message" to "Verification code sent."))
        }
    }

    override suspend fun verifyAndRegister(
        email: String,
        token: String,
        password: String
    ): Response<AuthResponse> = call("verifyAndRegister") {
        val account = accounts[email]
        if (account == null || account.code != token) {
            failure(401)
        } else {
            account.code = null
            account.password = password
            success(session(email))
        }
    }

    override suspend fun forgotPassword(email: String): Response<Map<String, String>> = call("forgotPassword") {
        val account = accounts[email]
        if (account?.admin == true) {
            failure(403)
        } else if (account == null) {
            failure(404)
        } else if (email in codeThisMinute) {
            failure(429)
        } else {
            emailCode(email, account)
            success(mapOf("message" to "Reset code sent."))
        }
    }

    override suspend fun resetPassword(
        email: String,
        token: String,
        newPassword: String
    ): Response<AuthResponse> = call("resetPassword") {
        val account = accounts[email]
        if (account?.admin == true) {
            failure(403)
        } else if (account == null || account.code != token) {
            failure(401)
        } else {
            account.code = null
            if (account.password == newPassword) {
                failure(400)
            } else {
                account.password = newPassword
                success(session(email))
            }
        }
    }

    override suspend fun login(email: String, password: String): Response<AuthResponse> = call("login") {
        if (accounts[email]?.password == password) success(session(email)) else failure(401)
    }

    private fun <T> call(name: String, work: () -> Response<T>): Response<T> = when (faults.remove(name)) {
        null -> work()
        Fault.NO_CONNECTION -> throw ConnectException("Failed to connect to the server")
        Fault.REQUEST_LOST -> throw SocketTimeoutException("timeout")
        Fault.ANSWER_LOST -> {
            work()
            throw SocketTimeoutException("timeout")
        }
    }

    private fun emailCode(email: String, account: Account) {
        account.code = (nextCode++).toString()
        codeThisMinute += email
        codesSent++
    }

    private fun unknownPassword() = "temporary-${nextPassword++}"

    private fun session(email: String) = AuthResponse("access", "refresh", email, "user-1")

    private fun <T> success(body: T): Response<T> = Response.success(body)

    private fun <T> failure(code: Int): Response<T> = Response.error(code, "{}".toResponseBody())
}
