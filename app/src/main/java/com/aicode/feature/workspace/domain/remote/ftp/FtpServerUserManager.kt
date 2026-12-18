package com.aicode.feature.workspace.domain.remote.ftp

import org.apache.ftpserver.ftplet.Authentication
import org.apache.ftpserver.ftplet.AuthenticationFailedException
import org.apache.ftpserver.ftplet.Authority
import org.apache.ftpserver.ftplet.User
import org.apache.ftpserver.ftplet.UserManager
import org.apache.ftpserver.usermanager.AnonymousAuthentication
import org.apache.ftpserver.usermanager.UsernamePasswordAuthentication
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.ConcurrentLoginPermission
import org.apache.ftpserver.usermanager.impl.TransferRatePermission
import org.apache.ftpserver.usermanager.impl.WritePermission
import java.util.concurrent.ConcurrentHashMap

/**
 * 内置 FTP 的内存用户表：一个固定账号加可选的匿名账号，都落在同一个共享目录。
 *
 * 授权后即可执行任意文件操作，不再按路径过滤；密码明文比对。
 * 实现为具名类并在 proguard-rules.pro 里 keep：R8 full mode 对内置 FTP 的登录链路有误编译
 * （release 包登录恒 530，debug 不混淆正常），ftpserver / MINA 与本类均不参与 R8 优化。
 */
class FtpServerUserManager(
    username: String,
    password: String,
    private val anonymousAllowed: Boolean,
    sharedPath: String
) : UserManager {
    private val users = ConcurrentHashMap<String, User>()

    init {
        val authorities = listOf<Authority>(
            WritePermission(),
            ConcurrentLoginPermission(20, 20),
            TransferRatePermission(0, 0)
        )
        if (username.isNotBlank() && username != ANONYMOUS && password.isNotBlank()) {
            save(
                BaseUser().apply {
                    name = username
                    this.password = password
                    homeDirectory = sharedPath
                    this.authorities = authorities
                }
            )
        }
        if (anonymousAllowed) {
            save(
                BaseUser().apply {
                    name = ANONYMOUS
                    homeDirectory = sharedPath
                    this.authorities = authorities
                }
            )
        }
    }

    override fun getUserByName(name: String): User? = users[name]?.let { BaseUser(it) }

    override fun getAllUserNames(): Array<String> = users.keys.toTypedArray()

    override fun delete(name: String) {
        users.remove(name)
    }

    override fun save(user: User) {
        users[user.name] = BaseUser(user)
    }

    override fun doesExist(name: String): Boolean = users.containsKey(name)

    override fun authenticate(authentication: Authentication): User {
        val user = when (authentication) {
            is UsernamePasswordAuthentication -> authentication.username?.let { users[it] }?.takeIf {
                it.name != ANONYMOUS && !it.password.isNullOrBlank() &&
                    it.password == authentication.password
            }
            is AnonymousAuthentication -> if (anonymousAllowed) users[ANONYMOUS] else null
            else -> null
        }
        if (user == null || !user.enabled) throw AuthenticationFailedException()
        return BaseUser(user)
    }

    override fun getAdminName(): String? = null

    override fun isAdmin(name: String): Boolean = false

    private companion object {
        const val ANONYMOUS = "anonymous"
    }
}
