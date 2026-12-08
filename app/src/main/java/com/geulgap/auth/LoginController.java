package com.geulgap.auth;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

@RestController
class LoginController {

	private final LoginService loginService;

	LoginController(LoginService loginService) {
		this.loginService = loginService;
	}

	@PostMapping("/auth/login")
	AccessTokenResponse login(@Valid @RequestBody LoginRequest request) {
		return new AccessTokenResponse(loginService.login(request.email(), request.password()));
	}

}
