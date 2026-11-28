package com.shamim.remotemonitor

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
