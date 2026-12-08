package uk.gegc.quizmaker.features.live.application.impl;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

final class LiveProjectionIdentity {
    private LiveProjectionIdentity() { }

    static String pseudonym(UUID session, UUID membership) {
        return "Player " + digest("member:" + session + ":" + membership).substring(0, 20);
    }

    static String digest(String material) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
