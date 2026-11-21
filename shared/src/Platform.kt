package com.example.remotemonitor

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
