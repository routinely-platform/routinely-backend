package com.routinely.web.openapi;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** {@link ApiErrorCode}의 컨테이너. 직접 쓰지 않고 {@code @ApiErrorCode}를 여러 번 단다. */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ApiErrorCodes {

    ApiErrorCode[] value();
}
