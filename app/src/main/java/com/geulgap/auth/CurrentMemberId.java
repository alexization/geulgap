package com.geulgap.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.security.core.annotation.AuthenticationPrincipal;

// 컨트롤러가 요청한 회원의 id를 받는 유일한 방법이다. 토큰의 subject를 읽을 뿐 DB에서 회원을 다시 확인하지 않는다.
// 토큰 없는 요청이면 null이다(principal이 JWT가 아니라 문자열 "anonymousUser"다). 로그인이 필요한 경로에서는 항상 값이 있다.
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@AuthenticationPrincipal(expression = "#this instanceof T(org.springframework.security.oauth2.jwt.Jwt) ? T(java.lang.Long).valueOf(subject) : null")
public @interface CurrentMemberId {
}
