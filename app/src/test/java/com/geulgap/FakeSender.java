package com.geulgap;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

// 가짜 발송 서버. POST /notifications/send의 본문을 기록하고, 평소에는 200으로 답한다.
// 모든 테스트 클래스가 하나를 같이 쓰므로, 응답 코드나 지연을 바꾼 테스트는 끝나면 reset을 부른다.
public class FakeSender {

	private final List<String> requests = new CopyOnWriteArrayList<>();

	private final HttpServer server;

	private volatile int status = 200;

	private volatile long delayMs = 0;

	FakeSender() {
		try {
			server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
		server.createContext("/notifications/send", exchange -> {
			requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			try {
				Thread.sleep(delayMs);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
		// 기본은 스레드 하나라서 늦게 답하는 요청이 다른 요청을 막는다.
		server.setExecutor(Executors.newCachedThreadPool());
		server.start();
	}

	String baseUrl() {
		return "http://localhost:" + server.getAddress().getPort();
	}

	public void respondWith(int status) {
		this.status = status;
	}

	public void delay(long delayMs) {
		this.delayMs = delayMs;
	}

	public void reset() {
		status = 200;
		delayMs = 0;
	}

	// 받은 요청의 본문. 모든 테스트가 같이 쌓으므로 recipientId로 골라 쓴다.
	public List<String> requests() {
		return List.copyOf(requests);
	}

	// 빈의 close로 불린다.
	void close() {
		server.stop(0);
	}

}
