package org.study.support

import io.kotest.core.annotation.Condition
import io.kotest.core.spec.Spec
import io.kotest.engine.TestAbortedException
import kotlin.reflect.KClass

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class IntegrationEnvironment(val flag: String)

class RequiredEnvironment : Condition {
    override fun evaluate(kclass: KClass<out Spec>): Boolean {
        val flag = kclass.java.getAnnotation(IntegrationEnvironment::class.java)?.flag ?: return false
        return System.getenv(flag) == "1"
    }
}

// Kotest는 생명주기 훅의 예외를 실패로 처리하므로 테스트 본문에서 호출한다.
fun requireTestEnvironment(available: Boolean, reason: String) {
    if (!available) throw TestAbortedException(reason)
}
