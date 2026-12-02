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
import java.time.format.DateTimeParseException;

/**
 * 쿼리 원문이 ISO 날짜(YYYY-MM-DD)인지 본다(#225). 모양은 맞지만 없는 날짜(2026-02-30)도 거부한다.
 *
 * <p>null은 통과한다. 빈 값 · 공백뿐인 값은 {@link #blankInvalid()}가 true면 형식 오류, false면 값 없음이다.
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = DateParam.Validator.class)
public @interface DateParam {

    String message();

    /** true면 "파라미터는 왔지만 비어 있음"을 형식 오류로 본다. */
    boolean blankInvalid() default false;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<DateParam, String> {

        private boolean blankInvalid;

        @Override
        public void initialize(DateParam rule) {
            this.blankInvalid = rule.blankInvalid();
        }

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null) {
                return true;
            }
            if (value.isBlank()) {
                return !blankInvalid;
            }
            try {
                QueryValues.toDate(value);
                return true;
            } catch (DateTimeParseException e) {
                return false;
            }
        }
    }
}
