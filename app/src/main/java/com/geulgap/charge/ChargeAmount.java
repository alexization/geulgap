package com.geulgap.charge;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

// 충전 금액 규칙. 1회 최대가 보유 한도와 같은 500,000이라 그보다 큰 금액은 잔액이 0이어도 한도를 넘는다.
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ChargeAmount.Validator.class)
@interface ChargeAmount {

	String message() default "충전 금액은 1,000 이상 500,000 이하의 1,000 단위여야 합니다";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<ChargeAmount, Long> {

		@Override
		public boolean isValid(Long amount, ConstraintValidatorContext context) {
			return amount == null || (amount >= 1_000 && amount <= 500_000 && amount % 1_000 == 0);
		}

	}

}
