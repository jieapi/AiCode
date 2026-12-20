package com.aicode.core.net

import com.aicode.core.util.FileLogger
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** GitHub 访问令牌来源；由 credentials 实现并绑定（取该主机的 git 凭据 token）。 */
interface GitHubTokenLookup {
    suspend fun tokenFor(host: String): String?
}

/** GitHub API 已限流；[resetAtEpochSeconds] 是额度恢复的 Unix 秒。 */
class GitHubRateLimitException(val resetAtEpochSeconds: Long) :
    IOException("GitHub API rate limited until $resetAtEpochSeconds")

/** 只有 403/429 且剩余额度为 0 才算限流；普通 403（无权限等）不算。 */
fun isGitHubRateLimited(statusCode: Int, remainingHeader: String?): Boolean =
    (statusCode == 403 || statusCode == 429) && remainingHeader?.trim() == "0"

/**
 * 宿主内置的 GitHub REST API 统一入口：固定请求头、可选 token、限流感知。
 * 只访问 `api.github.com`——token 仅在此处附带，永不经镜像或流向其他主机；
 * 镜像改写（[applyGitHubMirror]）也不覆盖该主机。
 */
@Singleton
class GitHubApi @Inject constructor(
    private val tokenLookup: GitHubTokenLookup
) {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .proxyAuthenticator(AppProxy.okHttpAuthenticator)
            .build()
    }

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    /** GET 并返回响应体文本；非 2xx 抛 [IOException]，限流抛 [GitHubRateLimitException]。 */
    suspend fun getJson(url: String): String = withContext(Dispatchers.IO) {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull()
        require(host == GITHUB_API_HOST) { "GitHubApi only accepts $GITHUB_API_HOST URLs" }
        val now = System.currentTimeMillis()
        if (now < rateLimitedUntilMs) throw GitHubRateLimitException(rateLimitedUntilMs / 1000)

        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "aicode-android")
            .get()
        tokenLookup.tokenFor(GITHUB_TOKEN_HOST)?.takeIf { it.isNotBlank() }?.let {
            builder.header("Authorization", "Bearer $it")
        }

        client.newCall(builder.build()).execute().use { response ->
            if (isGitHubRateLimited(response.code, response.header("X-RateLimit-Remaining"))) {
                val resetSec = response.header("X-RateLimit-Reset")?.toLongOrNull()
                    ?: (now / 1000 + DEFAULT_RATE_LIMIT_RETRY_SECONDS)
                rateLimitedUntilMs = resetSec * 1000
                FileLogger.w(TAG, "GitHub API 限流，额度恢复 epoch=$resetSec")
                throw GitHubRateLimitException(resetSec)
            }
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Empty body")
        }
    }

    private companion object {
        const val TAG = "GitHubApi"
        const val GITHUB_API_HOST = "api.github.com"
        const val GITHUB_TOKEN_HOST = "github.com"
        const val DEFAULT_RATE_LIMIT_RETRY_SECONDS = 60L
    }
}
