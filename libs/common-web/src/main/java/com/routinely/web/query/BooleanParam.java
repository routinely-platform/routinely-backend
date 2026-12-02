package com.routinely.web.query;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 쿼리 원문이 {@code true} · {@code false}인지 본다(#225, 대소문자 무시). Spring 기본 변환과 달리 {@code yes} · {@code 1} ·
 * {@code on}은 거부한다. null · 공백뿐인 값은 값 없음으로 통과한다.
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = BooleanParam.Validator.class)
public @interface BooleanParam {

    String message();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<BooleanParam, String> {

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            try {
                QueryValues.toBoolean(value);
                return true;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }
}
