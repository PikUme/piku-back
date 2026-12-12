ALTER TABLE users
    -- 닉네임 입력과 필수 동의가 남아 있으면 TRUE, 가입이 완료되면 FALSE
    ADD COLUMN onboarding_required BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE user_google_links (
    -- Google 계정이 연결된 서비스 회원 ID
    user_id varchar(36) NOT NULL,
    -- Google이 계정에 부여한 고유 식별자
    google_sub varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL,
    -- 연결된 Google 계정의 표시용 이메일
    google_email varchar(255) NOT NULL,
    -- 재연동 전의 해제 요청을 구분하기 위해 연동할 때마다 새로 발급하는 값
    google_link_version varchar(36) NOT NULL,
    -- 연결 정보 생성 시각
    created_at datetime(6) DEFAULT NULL,
    -- 연결 정보 마지막 수정 시각
    updated_at datetime(6) DEFAULT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT uk_user_google_links_google_sub UNIQUE (google_sub),
    CONSTRAINT fk_user_google_links_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
