package com.geulgap.channel;

// 열람 기간. 구매할 때 열람 권한에 적히고, 그 값에 따른 동작은 PostAccess.expiresAt에 있다.
public enum AccessPeriod {

	PERMANENT, LIMITED

}
