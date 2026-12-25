package com.ayar.agent.api

import org.json.JSONObject

/**
 * 3.7 (Kotlin 2.x / K2): the compiler resolves org.json.JSONObject against android.jar's stub, which has no
 * `similar()`; at test runtime the real org.json (testImplementation 'org.json:json') is on the classpath, so the
 * same `JSONObject.similar(Object)` is called through reflection. Semantics unchanged.
 */
internal fun jsonSimilar(a: JSONObject, b: Any?): Boolean =
    JSONObject::class.java.getMethod("similar", Any::class.java).invoke(a, b) as Boolean
