package com.thesis.lumine.viewmodel

import com.thesis.lumine.data.api.errorMessage
import com.thesis.lumine.data.api.neverReachedServer
import com.thesis.lumine.data.api.toUserMessage
import com.thesis.lumine.data.model.AuthResponse
import com.thesis.lumine.data.repository.SignUpCalls
import retrofit2.Response
import java.io.IOException

/**
 * Signing up with an emailed code. An answer can get lost on a bad connection after the server
 * already did the work, so every step can be repeated without getting stuck.
 */
class SignUp(
    private val calls: SignUpCalls,
    private val describe: (Response<*>, String) -> String = { response, fallback ->
        response.errorMessage(fallback)
    }
) {
    sealed interface Outcome {
        data class CodeSent(val note: String?) : Outcome
        data class SignedIn(val session: AuthResponse) : Outcome
        data class Failed(val message: String) : Outcome
    }

    var email = ""
        private set
    private var password = ""

    /** The email already has an account, so the code goes through the password reset. */
    private var throughReset = false
    private var hadAccount = false

    /** The last verify got no answer, so the account may exist by now. */
    private var verifyUnanswered = false

    val isStarted: Boolean
        get() = email.isNotEmpty()

    fun start(email: String, password: String) {
        this.email = email
        this.password = password
        throughReset = false
        hadAccount = false
        verifyUnanswered = false
    }

    suspend fun requestCode(resend: Boolean): Outcome {
        val response = try {
            calls.sendOtp(email)
        } catch (e: IOException) {
            return when {
                e.neverReachedServer() -> Outcome.Failed(e.toUserMessage())
                resend -> Outcome.Failed(RESEND_UNANSWERED)
                else -> Outcome.CodeSent(CODE_UNANSWERED)
            }
        }
        return when {
            response.isSuccessful -> codeSent(throughReset = false)
            response.code() == 409 -> finishExistingAccount(resend)
            response.code() == 429 -> Outcome.Failed(TOO_MANY_REQUESTS)
            else -> Outcome.Failed(describe(response, if (resend) RESEND_FAILED else SEND_FAILED))
        }
    }

    suspend fun verify(code: String): Outcome {
        val response = try {
            if (throughReset) {
                calls.resetPassword(email, code, password)
            } else {
                calls.verifyAndRegister(email, code, password)
            }
        } catch (e: IOException) {
            if (e.neverReachedServer()) return Outcome.Failed(e.toUserMessage())
            verifyUnanswered = true
            return signIn() ?: Outcome.Failed(VERIFY_UNANSWERED)
        }

        val session = response.body()
        if (response.isSuccessful && session != null) return Outcome.SignedIn(session)

        // The account may have been made by an earlier try whose answer got lost.
        if (response.code() >= 500) verifyUnanswered = true
        if (verifyUnanswered || (throughReset && response.code() == 400)) {
            signIn()?.let { return it }
        }

        return Outcome.Failed(
            when (response.code()) {
                401 -> INVALID_CODE
                429 -> TOO_MANY_REQUESTS
                else -> describe(response, INVALID_CODE)
            }
        )
    }

    private suspend fun finishExistingAccount(resend: Boolean): Outcome {
        signIn()?.let { return it }
        if (!resend) hadAccount = true

        val response = try {
            calls.forgotPassword(email)
        } catch (e: IOException) {
            if (e.neverReachedServer()) return Outcome.Failed(e.toUserMessage())
            throughReset = true
            return if (resend) Outcome.Failed(RESEND_UNANSWERED) else Outcome.CodeSent(CODE_UNANSWERED)
        }
        return when {
            response.isSuccessful -> codeSent(throughReset = true)
            response.code() == 403 -> Outcome.Failed(ALREADY_REGISTERED)
            response.code() == 429 && !resend -> {
                throughReset = true
                Outcome.CodeSent(CODE_RECENT)
            }
            response.code() == 429 -> Outcome.Failed(TOO_MANY_REQUESTS)
            else -> Outcome.Failed(describe(response, if (resend) RESEND_FAILED else SEND_FAILED))
        }
    }

    private fun codeSent(throughReset: Boolean): Outcome {
        this.throughReset = throughReset
        verifyUnanswered = false
        return Outcome.CodeSent(if (hadAccount) EXISTING_ACCOUNT else null)
    }

    /** Signs in with the chosen password, or null when that doesn't work. */
    private suspend fun signIn(): Outcome.SignedIn? {
        val response = try {
            calls.login(email, password)
        } catch (e: IOException) {
            return null
        }
        val session = response.body()
        return if (response.isSuccessful && session != null) Outcome.SignedIn(session) else null
    }

    companion object {
        const val CODE_UNANSWERED =
            "The connection dropped before we heard back, so your code may still be on its way. " +
                "If it hasn't arrived in a minute, tap Resend code."
        const val RESEND_UNANSWERED =
            "The connection dropped before we heard back. If a new code hasn't arrived in a " +
                "minute, tap Resend code again."
        const val VERIFY_UNANSWERED =
            "The connection dropped before we heard back. Check your internet, then tap " +
                "Verify & Create Account again."
        const val EXISTING_ACCOUNT =
            "This email has been used to sign up before. Entering the code confirms it's yours " +
                "and sets the password you just chose."
        const val CODE_RECENT =
            "A code was sent to this email a moment ago. Enter it here, or tap Resend code when " +
                "the timer runs out."
        const val ALREADY_REGISTERED =
            "An account with this email already exists. Please log in instead."
        const val SEND_FAILED = "Couldn't send the code. Please check your email address."
        const val RESEND_FAILED = "Couldn't send a new code. Please try again."
    }
}
