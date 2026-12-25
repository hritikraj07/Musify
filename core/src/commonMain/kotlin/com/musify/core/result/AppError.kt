package com.musify.core.result

import kotlinx.serialization.Serializable

@Serializable
sealed interface AppError {
    val message: String

    @Serializable
    data class NetworkUnavailable(
        override val message: String = "You are offline. Check your connection and try again."
    ) : AppError

    @Serializable
    data class ProviderUnavailable(
        val providerName: String,
        override val message: String
    ) : AppError

    @Serializable
    data class StreamUnavailable(
        override val message: String = "This stream is currently unavailable."
    ) : AppError

    @Serializable
    data class RateLimited(
        val providerName: String,
        val retryAfterSeconds: Int? = null,
        override val message: String = retryAfterSeconds?.let {
            "Too many requests. Please wait ${it}s and try again."
        } ?: "Too many requests. Please try again shortly."
    ) : AppError

    @Serializable
    data class Unauthorized(
        override val message: String = "Authentication required or credentials are invalid."
    ) : AppError

    @Serializable
    data class OtpInvalidOrExpired(
        val remainingAttempts: Int? = null,
        override val message: String = "Invalid or expired verification code."
    ) : AppError

    @Serializable
    data class ValidationError(
        override val message: String
    ) : AppError

    @Serializable
    data class PermissionDenied(
        val permission: String,
        override val message: String
    ) : AppError

    @Serializable
    data class NotFound(
        override val message: String = "Requested content could not be found."
    ) : AppError

    @Serializable
    data class Unknown(
        override val message: String = "Something went wrong.",
        val causeMessage: String? = null
    ) : AppError
}

sealed interface AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>
    data class Error(val error: AppError) : AppResult<Nothing>

    val isSuccess: Boolean get() = this is Success
    val isError: Boolean get() = this is Error

    fun getOrNull(): T? = (this as? Success)?.data
    fun errorOrNull(): AppError? = (this as? Error)?.error
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Error -> this
}

inline fun <T> AppResult<T>.onSuccess(block: (T) -> Unit): AppResult<T> {
    if (this is AppResult.Success) block(data)
    return this
}

inline fun <T> AppResult<T>.onError(block: (AppError) -> Unit): AppResult<T> {
    if (this is AppResult.Error) block(error)
    return this
}
