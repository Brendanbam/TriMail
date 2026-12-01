package com.trimail.data.repository

import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Singleton

/** One state boundary for cache mutations, queued actions and account removal. */
@Singleton
class MailStateLock @Inject constructor() {
    val mutex = Mutex()
}
