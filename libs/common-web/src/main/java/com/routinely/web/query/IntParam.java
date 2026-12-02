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
 * 쿼리 원문(String)이 int로 변환되고 범위 안인지 본다(#225). 오류는 문구 하나만 낸다 — 같은 필드에 제약을 둘 걸면
 * {@code GlobalExceptionHandler}가 마지막 것만 남기므로, 형식 · 범위 · 공백을 이 검증기 하나가 순서대로 본다.
 *
 * <p>null(파라미터 없음)은 통과한다. 공백뿐인 값은 {@link #blankMessage()}가 있으면 거부하고, 없으면 값 없음으로 통과한다.
 * 문구는 완성된 문장으로 적는다("limit은" 처럼 조사가 필드마다 다르다).
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = IntParam.Validator.class)
public @interface IntParam {

    /** 정수가 아니거나 int 범위를 넘을 때. */
    String message();

    int min() default Integer.MIN_VALUE;

    String minMessage() default "";

    int max() default Integer.MAX_VALUE;

    String maxMessage() default "";

    /** 공백뿐인 값을 거부할 때의 문구. 비우면 공백뿐인 값은 값 없음으로 본다. */
    String blankMessage() default "";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<IntParam, String> {

        private IntParam rule;

        @Override
        public void initialize(IntParam rule) {
            this.rule = rule;
        }

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null) {
                return true;
            }
            if (value.isBlank()) {
                return rule.blankMessage().isEmpty() || Violations.fail(context, rule.blankMessage());
            }
            int parsed;
            try {
                parsed = QueryValues.toInt(value);
            } catch (NumberFormatException e) {
                return Violations.fail(context, rule.message());
            }
            if (parsed < rule.min()) {
                return Violations.fail(context, rule.minMessage());
            }
            if (parsed > rule.max()) {
                return Violations.fail(context, rule.maxMessage());
            }
            return true;
        }
    }
}
