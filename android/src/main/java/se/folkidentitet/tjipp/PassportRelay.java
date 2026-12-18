package se.folkidentitet.tjipp;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class PassportRelay {
    private final String id, token;
    private final JSONObject initial;
    private final ChipSession session;

    PassportRelay(JSONObject initial) throws IOException {
        id = token(initial, "id");
        token = token(initial, "chipToken");
        command(initial, 0);
        this.initial = initial;
        session = new ChipSession(id);
    }

    JSONObject exchange(ChipSession.Channel chip, PassportReader.Step step) throws Exception {
        try {
            JSONObject message = initial;
            for (int sequence = 0; sequence < 128; sequence++) {
                String response = session.step(id, sequence, command(message, sequence), chip);
                JSONObject request = new JSONObject().put("id", id).put("chipToken", token)
                    .put("sequence", sequence).put("response", response);
                message = step.exchange(request);
                if (message != null && "verified".equals(message.opt("type"))) {
                    if (!id.equals(message.opt("id")) || !Integer.valueOf(3).equals(message.opt("frameCount")))
                        throw new IOException("Chip session");
                    token(message, "nonce");
                    JSONArray poses = message.optJSONArray("poses");
                    Set<String> remaining = new HashSet<>(Arrays.asList("front", "right", "left"));
                    if (poses == null || poses.length() != 3) throw new IOException("Pose count");
                    for (int i = 0; i < 3; i++)
                        if (!remaining.remove(poses.opt(i))) throw new IOException("Pose");
                    return message;
                }
            }
            throw new IOException("Chip limit");
        } finally {
            session.close();
        }
    }

    private String command(JSONObject message, int sequence) throws IOException {
        if (message == null || !"command".equals(message.opt("type"))
            || !Integer.valueOf(sequence).equals(message.opt("sequence"))
            || !(message.opt("command") instanceof String)
            || (message.has("id") && !id.equals(message.opt("id")))
            || (message.has("chipToken") && !token.equals(message.opt("chipToken"))))
            throw new IOException("Chip command");
        return (String) message.opt("command");
    }

    private static String token(JSONObject message, String field) throws IOException {
        Object value = message == null ? null : message.opt(field);
        if (!(value instanceof String text) || !text.matches("[A-Za-z0-9_-]{43}"))
            throw new IOException("Chip token");
        return text;
    }
}
