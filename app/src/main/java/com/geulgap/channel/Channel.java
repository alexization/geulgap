package com.geulgap.channel;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
public class Channel {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long creatorId;

	private String name;

	@Enumerated(EnumType.STRING)
	private AccessPeriod accessPeriod;

	protected Channel() {
	}

	Channel(Long creatorId, String name, AccessPeriod accessPeriod) {
		this.creatorId = creatorId;
		this.name = name;
		this.accessPeriod = accessPeriod;
	}

	void update(String name, AccessPeriod accessPeriod) {
		this.name = name;
		this.accessPeriod = accessPeriod;
	}

	public Long getId() {
		return id;
	}

	public Long getCreatorId() {
		return creatorId;
	}

	public String getName() {
		return name;
	}

	public AccessPeriod getAccessPeriod() {
		return accessPeriod;
	}

}
