package com.afrouzi.dnsmaster.data.servicetest

import kotlinx.serialization.Serializable

/** One server that a game or service needs in order to work. */
@Serializable
data class CheckEndpoint(
    val host: String,
    val path: String = "/",
    val port: Int = 443,
    /** False for game servers that speak their own protocol: only the TCP connection is tested. */
    val tls: Boolean = true
)

@Serializable
data class CheckService(
    val id: String,
    val nameFa: String,
    val nameEn: String,
    val endpoints: List<CheckEndpoint>,
    /** Endpoints were recorded from the installed app of this package on this device. */
    val recordedPackage: String? = null
) {
    val isRecorded get() = recordedPackage != null
    fun name(isPersian: Boolean) = if (isPersian) nameFa else nameEn
}

object ServiceCatalog {

    private fun https(vararg hostAndPath: String) = hostAndPath.map {
        val host = it.substringBefore('/')
        CheckEndpoint(host, "/" + it.substringAfter('/', ""))
    }

    /**
     * Only login, API and download hosts that the service cannot work without. Games whose servers
     * are not publicly documented are left out on purpose: they are tested by recording them.
     *
     * An address must answer without 403 or 5xx from a country that is not sanctioned. Many root and
     * login pages refuse every automated request, which would look like a sanction here.
     */
    val games = listOf(
        CheckService("steam", "استیم", "Steam", https(
            "api.steampowered.com/ISteamWebAPIUtil/GetServerInfo/v1/", "store.steampowered.com", "steamcommunity.com")),
        CheckService("epic", "اپیک و فورتنایت", "Epic Games / Fortnite", https(
            "account-public-service-prod.ol.epicgames.com/account/api/oauth/verify",
            "fortnite-public-service-prod11.ol.epicgames.com/fortnite/api/version")),
        CheckService("riot", "رایت (ولورانت، لول)", "Riot (Valorant, LoL)", https(
            "auth.riotgames.com", "clientconfig.rpg.riotgames.com")),
        CheckService("cod_console", "کالاف دیوتی (کنسول و PC)", "Call of Duty (console, PC)", https(
            "user-consent.prod.demonware.net")),
        CheckService("supercell", "سوپرسل (کلش، براول)", "Supercell (Clash, Brawl)",
            listOf(
                CheckEndpoint("game.clashofclans.com", port = 9339, tls = false),
                CheckEndpoint("game.clashroyaleapp.com", port = 9339, tls = false),
                CheckEndpoint("game.brawlstarsgame.com", port = 9339, tls = false)
            ) + https("id.supercell.com")),
        CheckService("ea", "الکترونیک آرتز (EA)", "EA", https("accounts.ea.com/connect/auth", "gateway.ea.com")),
        CheckService("playstation", "شبکه پلی‌استیشن", "PlayStation Network", https(
            "ca.account.sony.com/api/v1/oauth/token", "store.playstation.com")),
        CheckService("roblox", "روبلاکس", "Roblox", https(
            "www.roblox.com", "clientsettings.roblox.com/v2/client-version/WindowsPlayer")),
        CheckService("battlenet", "بتل‌نت (بلیزارد)", "Battle.net", https("oauth.battle.net", "us.battle.net")),
        CheckService("minecraft", "ماینکرفت", "Minecraft", https(
            "api.minecraftservices.com/minecraft/profile", "sessionserver.mojang.com/session/minecraft/profile/069a79f444e94726a5befca90e38aaf5"))
    )

    val services = listOf(
        CheckService("android_dev", "اندروید (توسعه‌دهندگان)", "Android Developers", https(
            "developer.android.com", "dl.google.com/android/repository/repository2-3.xml")),
        CheckService("docker", "داکر", "Docker", https(
            "registry-1.docker.io/v2/", "auth.docker.io/token", "hub.docker.com")),
        CheckService("firebase", "فایربیس", "Firebase", https("firebase.google.com", "console.firebase.google.com")),
        CheckService("google_cloud", "گوگل کلود", "Google Cloud", https("cloud.google.com", "console.cloud.google.com")),
        CheckService("gemini", "جمینای", "Gemini", https("gemini.google.com", "aistudio.google.com")),
        CheckService("openai_api", "OpenAI API", "OpenAI API", https("api.openai.com/v1/models")),
        CheckService("spotify", "اسپاتیفای", "Spotify", https("api.spotify.com/v1/me", "accounts.spotify.com")),
        CheckService("nvidia", "انویدیا", "NVIDIA", https("www.nvidia.com", "developer.nvidia.com")),
        CheckService("adobe", "ادوبی", "Adobe", https("ims-na1.adobelogin.com")),
        CheckService("jetbrains", "جت‌برینز", "JetBrains", https("plugins.jetbrains.com", "download.jetbrains.com")),
        CheckService("gitlab", "گیت‌لب", "GitLab", https("gitlab.com/api/v4/version")),
        CheckService("golang", "گو", "Go", https("go.dev", "proxy.golang.org")),
        CheckService("nuget", "نیوگت", "NuGet", https("api.nuget.org/v3/index.json"))
    )
}
