package pointandlearn;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;

// free dictionary api (dictionaryapi.dev)
// json cached in hashmap so each word only gets fetched once
public class DictionaryClient {

    public static final String API_URL = "https://api.dictionaryapi.dev/api/v2/entries/en/";
    private static final String NOT_FOUND = "<not found>";

    // stuff the sidebar shows
    public record Definition(String word, String phonetic, String partOfSpeech,
                             String definition, String example, String moreMeanings) {
    }

    // msg is ok to show user
    public static class LookupException extends Exception {
        public LookupException(String message) {
            super(message);
        }
    }

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    // word -> json (or NOT_FOUND)
    private final HashMap<String, String> cache = new HashMap<>();

    public Definition lookup(String rawWord) throws LookupException {
        String word = normalize(rawWord);
        if (word.isEmpty()) {
            throw new LookupException("That doesn't look like a word.");
        }
        String json = fetchCached(word);
        // plural fallback, apples -> apple
        if (json.equals(NOT_FOUND) && word.length() > 3 && word.endsWith("s")) {
            String singular = word.substring(0, word.length() - 1);
            String retry = fetchCached(singular);
            if (!retry.equals(NOT_FOUND)) {
                word = singular;
                json = retry;
            }
        }
        if (json.equals(NOT_FOUND)) {
            throw new LookupException("No definition found for \"" + word + "\".");
        }
        return parse(word, json);
    }

    public boolean isCached(String word) {
        synchronized (cache) {
            return cache.containsKey(normalize(word));
        }
    }

    private String fetchCached(String word) throws LookupException {
        synchronized (cache) {
            String hit = cache.get(word);
            if (hit != null) {
                return hit;
            }
        }
        String json = fetch(word);
        synchronized (cache) {
            cache.put(word, json);
        }
        return json;
    }

    private String fetch(String word) throws LookupException {
        String encoded = URLEncoder.encode(word, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest request = HttpRequest.newBuilder(URI.create(API_URL + encoded))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return switch (response.statusCode()) {
                case 200 -> response.body();
                case 404 -> NOT_FOUND;
                case 429 -> throw new LookupException("The dictionary is busy (too many requests). Try again in a minute.");
                default -> throw new LookupException("Dictionary server error (HTTP " + response.statusCode() + ").");
            };
        } catch (HttpTimeoutException e) {
            throw new LookupException("The dictionary took too long to answer. Check your internet connection.");
        } catch (ConnectException | UnknownHostException e) {
            throw new LookupException("No internet connection - can't reach the dictionary.");
        } catch (IOException e) {
            throw new LookupException("Network problem: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LookupException("Lookup was cancelled.");
        }
    }

    // json -> Definition. public for tests
    public static Definition parse(String word, String json) throws LookupException {
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray() || root.getAsJsonArray().isEmpty()) {
                throw new LookupException("No definition found for \"" + word + "\".");
            }
            JsonObject entry = root.getAsJsonArray().get(0).getAsJsonObject();
            String headword = text(entry, "word", word);
            String phonetic = text(entry, "phonetic", "");
            if (phonetic.isEmpty() && entry.has("phonetics")) {
                for (JsonElement p : entry.getAsJsonArray("phonetics")) {
                    phonetic = text(p.getAsJsonObject(), "text", "");
                    if (!phonetic.isEmpty()) {
                        break;
                    }
                }
            }

            JsonArray meanings = entry.has("meanings") ? entry.getAsJsonArray("meanings") : new JsonArray();
            if (meanings.isEmpty()) {
                throw new LookupException("No definition found for \"" + word + "\".");
            }
            JsonObject first = meanings.get(0).getAsJsonObject();
            JsonObject firstDef = first.getAsJsonArray("definitions").get(0).getAsJsonObject();

            StringBuilder more = new StringBuilder();
            for (int i = 1; i < meanings.size() && i < 4; i++) {
                JsonObject m = meanings.get(i).getAsJsonObject();
                JsonArray defs = m.getAsJsonArray("definitions");
                if (defs != null && !defs.isEmpty()) {
                    more.append("(").append(text(m, "partOfSpeech", "?")).append(") ")
                            .append(text(defs.get(0).getAsJsonObject(), "definition", ""))
                            .append("\n");
                }
            }

            return new Definition(headword, phonetic,
                    text(first, "partOfSpeech", ""),
                    text(firstDef, "definition", ""),
                    text(firstDef, "example", ""),
                    more.toString().trim());
        } catch (JsonParseException | IllegalStateException | NullPointerException | IndexOutOfBoundsException e) {
            throw new LookupException("The dictionary sent an answer the app couldn't read.");
        }
    }

    private static String text(JsonObject obj, String key, String fallback) {
        JsonElement e = obj.get(key);
        return (e == null || e.isJsonNull()) ? fallback : e.getAsString();
    }

    // lowercase, only letters ' and -
    static String normalize(String word) {
        if (word == null) {
            return "";
        }
        String w = word.toLowerCase(Locale.ROOT).replaceAll("[^a-z'\\-]", "");
        return w.replaceAll("^['\\-]+|['\\-]+$", "");
    }
}
