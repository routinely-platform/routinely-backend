package com.routinely.web.query;

import jakarta.validation.ConstraintValidatorContext;

/** 검증기가 상황에 맞는 문구 하나로 실패를 알린다. 기본 문구는 끈다. */
final class Violations {

    private Violations() {
    }

    static boolean fail(ConstraintValidatorContext context, String message) {
        context.disableDefaultConstraintViolation();
        // 문구는 어노테이션 속성(개발자가 쓴 문장)과 enum 이름뿐이다. EL · {} 치환 문자가 들어가지 않게 이스케이프한다
        context.buildConstraintViolationWithTemplate(escape(message)).addConstraintViolation();
        return false;
    }

    private static String escape(String message) {
        return message.replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}").replace("$", "\\$");
    }
}
