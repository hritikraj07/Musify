package com.musify.backend.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.util.concurrent.TimeUnit
import jakarta.mail.Authenticator
import jakarta.mail.Message
import jakarta.mail.PasswordAuthentication
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.Properties

interface VerificationEmailSender {
    val isConfigured: Boolean
    suspend fun sendVerificationOtp(toEmail: String, recipientName: String, otpCode: String, expiresMinutes: Int): Result<Unit>
}

/**
 * Sends Musify HTML OTP emails using either:
 * 1. SMTP (`MUSIFY_SMTP_HOST`, `MUSIFY_SMTP_PORT`, `MUSIFY_SMTP_USERNAME`, `MUSIFY_SMTP_PASSWORD`, `MUSIFY_EMAIL_FROM`), OR
 * 2. Resend Transactional API (`MUSIFY_RESEND_API_KEY`, `MUSIFY_EMAIL_FROM`).
 *
 * Credentials are read strictly from server environment variables. Never hardcoded.
 */
class EnvConfiguredEmailSender(
    private val envProvider: (String) -> String? = { System.getenv(it) },
    private val httpClient: HttpClient = HttpClient(OkHttp) {
        engine {
            config {
                connectTimeout(10, TimeUnit.SECONDS)
                readTimeout(15, TimeUnit.SECONDS)
                writeTimeout(15, TimeUnit.SECONDS)
            }
        }
    }
) : VerificationEmailSender {

    private val fromAddress: String get() = envProvider("MUSIFY_EMAIL_FROM")?.trim().orEmpty()
    private val smtpHost: String get() = envProvider("MUSIFY_SMTP_HOST")?.trim().orEmpty()
    private val smtpPort: Int get() = envProvider("MUSIFY_SMTP_PORT")?.trim()?.toIntOrNull() ?: 587
    private val smtpUser: String get() = envProvider("MUSIFY_SMTP_USERNAME")?.trim().orEmpty()
    private val smtpPass: String get() = envProvider("MUSIFY_SMTP_PASSWORD")?.trim().orEmpty()
    private val smtpStartTls: Boolean get() = envProvider("MUSIFY_SMTP_STARTTLS")?.trim()?.lowercase() != "false"
    private val resendApiKey: String get() = envProvider("MUSIFY_RESEND_API_KEY")?.trim().orEmpty()

    private val smtpConfigured: Boolean
        get() = smtpHost.isNotEmpty() && smtpUser.isNotEmpty() && smtpPass.isNotEmpty() && fromAddress.isNotEmpty()

    private val resendConfigured: Boolean
        get() = resendApiKey.isNotEmpty() && fromAddress.isNotEmpty()

    override val isConfigured: Boolean
        get() = smtpConfigured || resendConfigured

    override suspend fun sendVerificationOtp(
        toEmail: String,
        recipientName: String,
        otpCode: String,
        expiresMinutes: Int
    ): Result<Unit> {
        if (!isConfigured) {
            return Result.failure(
                IllegalStateException(
                    "Email delivery is not configured on the auth server. Configure MUSIFY_SMTP_HOST/MUSIFY_SMTP_USERNAME/MUSIFY_SMTP_PASSWORD/MUSIFY_EMAIL_FROM or MUSIFY_RESEND_API_KEY/MUSIFY_EMAIL_FROM."
                )
            )
        }
        val subject = "Your Musify verification code: $otpCode"
        val html = buildMusifyOtpHtml(recipientName = recipientName, otpCode = otpCode, expiresMinutes = expiresMinutes)

        return if (resendConfigured) {
            sendViaResend(toEmail, subject, html)
        } else {
            sendViaSmtp(toEmail, subject, html)
        }
    }

    private suspend fun sendViaSmtp(toEmail: String, subject: String, html: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val props = Properties().apply {
                    put("mail.smtp.auth", "true")
                    put("mail.smtp.host", smtpHost)
                    put("mail.smtp.port", smtpPort.toString())
                    put("mail.smtp.connectiontimeout", "10000")
                    put("mail.smtp.timeout", "10000")
                    if (smtpPort == 465) {
                        put("mail.smtp.ssl.enable", "true")
                    } else if (smtpStartTls) {
                        put("mail.smtp.starttls.enable", "true")
                        put("mail.smtp.starttls.required", "true")
                    }
                }
                val session = Session.getInstance(
                    props,
                    object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication =
                            PasswordAuthentication(smtpUser, smtpPass)
                    }
                )
                val message = MimeMessage(session).apply {
                    setFrom(InternetAddress(fromAddress, "Musify"))
                    setRecipients(Message.RecipientType.TO, InternetAddress.parse(toEmail, false))
                    setSubject(subject, "UTF-8")
                    setContent(html, "text/html; charset=UTF-8")
                }
                Transport.send(message)
            }
        }

    @Serializable
    private data class ResendRequest(
        val from: String,
        val to: List<String>,
        val subject: String,
        val html: String
    )

    private suspend fun sendViaResend(toEmail: String, subject: String, html: String): Result<Unit> =
        runCatching {
            val response = httpClient.post("https://api.resend.com/emails") {
                header(HttpHeaders.Authorization, "Bearer $resendApiKey")
                contentType(ContentType.Application.Json)
                setBody(ResendRequest(from = "Musify <$fromAddress>", to = listOf(toEmail), subject = subject, html = html))
            }
            if (response.status.value !in 200..299) {
                error("Email API rejected request (${response.status.value}): ${response.bodyAsText()}")
            }
        }

    companion object {
        fun buildMusifyOtpHtml(recipientName: String, otpCode: String, expiresMinutes: Int): String {
            val safeName = recipientName
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
            return """
                <!DOCTYPE html>
                <html lang="en">
                <head><meta charset="UTF-8"><title>Verify your Musify email</title></head>
                <body style="margin:0;padding:0;background-color:#F6F4EF;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#181A1D;">
                  <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="padding:32px 16px;">
                    <tr>
                      <td align="center">
                        <table role="presentation" width="100%" style="max-width:480px;background-color:#FFFFFF;border:1px solid #DAD5CA;border-radius:8px;padding:32px;">
                          <tr>
                            <td>
                              <p style="margin:0 0 8px 0;font-size:12px;letter-spacing:1.4px;text-transform:uppercase;color:#DE5857;font-weight:700;">MUSIFY</p>
                              <h1 style="margin:0 0 16px 0;font-size:22px;font-weight:600;color:#181A1D;">Verify your email address</h1>
                              <p style="margin:0 0 20px 0;font-size:15px;line-height:1.5;color:#535862;">
                                Hi $safeName, enter the verification code below to finish creating your Musify account:
                              </p>
                              <div style="background-color:#262A33;color:#F3F5FA;font-size:32px;font-weight:700;letter-spacing:8px;text-align:center;padding:18px 24px;border-radius:10px;margin:0 0 20px 0;">
                                $otpCode
                              </div>
                              <p style="margin:0 0 12px 0;font-size:13px;line-height:1.5;color:#535862;">
                                This code expires in <strong>$expiresMinutes minutes</strong> and can only be used once.
                              </p>
                              <hr style="border:none;border-top:1px solid #DAD5CA;margin:20px 0;" />
                              <p style="margin:0;font-size:12px;line-height:1.5;color:#6B707B;">
                                Security notice: Musify will never ask you for this verification code by phone or message. If you did not request an account, you can safely ignore this email.
                              </p>
                            </td>
                          </tr>
                        </table>
                      </td>
                    </tr>
                  </table>
                </body>
                </html>
            """.trimIndent()
        }
    }
}
