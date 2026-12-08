package com.geulgap.member;

import java.util.Locale;
import java.util.Optional;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geulgap.point.MemberPoint;
import com.geulgap.point.MemberPointRepository;

@Service
class MemberService {

	private final MemberRepository members;

	private final MemberPointRepository memberPoints;

	private final PasswordEncoder passwordEncoder;

	MemberService(MemberRepository members, MemberPointRepository memberPoints, PasswordEncoder passwordEncoder) {
		this.members = members;
		this.memberPoints = memberPoints;
		this.passwordEncoder = passwordEncoder;
	}

	// 중복 이메일은 미리 조회하지 않는다. 유일 제약 위반(DataIntegrityViolationException)이 그대로 올라간다.
	@Transactional
	Member signUp(String email, String password, String nickname) {
		Member member = members.save(
				new Member(email.toLowerCase(Locale.ROOT), passwordEncoder.encode(password), nickname));
		memberPoints.save(new MemberPoint(member.getId()));
		return member;
	}

	@Transactional(readOnly = true)
	Optional<Member> find(long id) {
		return members.findById(id);
	}

}
