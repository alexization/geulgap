package com.geulgap.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.security.core.annotation.AuthenticationPrincipal;

// 컨트롤러가 요청한 회원의 id를 받는 유일한 방법이다. 토큰의 subject를 읽을 뿐 DB에서 회원을 다시 확인하지 않는다.
// 로그인이 필요한 경로에서만 쓴다. 열린 경로에 토큰 없이 오면 principal이 문자열 "anonymousUser"라서 식이 실패하고 500이 난다.
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@AuthenticationPrincipal(expression = "T(java.lang.Long).valueOf(subject)")
public @interface CurrentMemberId {
}
