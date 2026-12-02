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

/** 쿼리 원문이 long으로 변환되는지 본다(#225). null · 공백뿐인 값은 값 없음으로 통과한다. */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = LongParam.Validator.class)
public @interface LongParam {

    String message();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<LongParam, String> {

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            try {
                QueryValues.toLong(value);
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }
    }
}
