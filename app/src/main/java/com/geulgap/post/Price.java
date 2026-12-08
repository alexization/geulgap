package com.geulgap.post;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

// 가격 규칙. 작성과 수정이 같은 요청 DTO에서 이 검사를 지난다.
// 0~100,000이고 100의 배수면 "0(무료)이거나 100~100,000의 100 단위"와 같다. 0과 100 사이에는 100의 배수가 없다.
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = Price.Validator.class)
@interface Price {

	String message() default "가격은 0 이상 100,000 이하의 100 단위여야 합니다";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<Price, Long> {

		@Override
		public boolean isValid(Long price, ConstraintValidatorContext context) {
			return price == null || (price >= 0 && price <= 100_000 && price % 100 == 0);
		}

	}

}
