package org.study

import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

internal fun requireUserId(value: String): String = value.trim().ifEmpty {
    throw ResponseStatusException(HttpStatus.BAD_REQUEST, "X-User-Id must not be blank")
}
