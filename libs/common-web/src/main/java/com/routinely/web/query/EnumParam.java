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
 * 쿼리 원문이 enum 상수 이름과 정확히 같은지 본다(#225, 대소문자 구분). null · 공백뿐인 값은 값 없음으로 통과한다.
 *
 * <p>{@link #message()}의 {@code %s} 자리에 허용값 목록(선언 순서, {@code ", "} 구분)이 들어간다.
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = EnumParam.Validator.class)
public @interface EnumParam {

    Class<? extends Enum<?>> type();

    /** 예: {@code "sort는 %s 중 하나여야 합니다."} */
    String message();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<EnumParam, String> {

        private EnumParam rule;

        @Override
        public void initialize(EnumParam rule) {
            this.rule = rule;
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public boolean isValid(String value, ConstraintValidatorContext context) {
            try {
                QueryValues.toEnum(value, (Class) rule.type());
                return true;
            } catch (IllegalArgumentException e) {
                return Violations.fail(context, rule.message().formatted(QueryValues.names(rule.type())));
            }
        }
    }
}
