package com.thesis.lumine.data.repository

import com.thesis.lumine.data.model.AuthResponse
import retrofit2.Response

/** The server calls signing up needs, so tests can stand in for the server. */
interface SignUpCalls {
    suspend fun sendOtp(email: String): Response<Map<String, String>>
    suspend fun verifyAndRegister(email: String, token: String, password: String): Response<AuthResponse>
    suspend fun forgotPassword(email: String): Response<Map<String, String>>
    suspend fun resetPassword(email: String, token: String, newPassword: String): Response<AuthResponse>
    suspend fun login(email: String, password: String): Response<AuthResponse>
}
