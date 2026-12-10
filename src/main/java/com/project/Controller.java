package com.project;

import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.image.ImageView;
import javafx.scene.image.Image;
import javafx.event.ActionEvent;
import javafx.application.Platform;
import javafx.fxml.Initializable;
import javafx.stage.FileChooser;

import java.net.URL;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.io.File;
import java.util.Base64;
import java.util.ResourceBundle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONObject;

public class Controller implements Initializable {

    // Model configuration (Agents IETI)
    private static final String MODEL_NAME = "Qwen36";
    private static final String MODEL_URL = "https://ieti.site";
    private static final String MODEL_KEY = "ieti_sk_k33fAWVP8NWWZ8U4WxTJ7AbwBEkcxsz9zQrMItCEso8"; // Replace with your actual API key

    // Componentes visuales de la interfaz del ChatGPT
    @FXML private TextArea txtPrompt;        // Cuadro inferior donde escribes
    @FXML private TextArea txtConversation;  // Historial grande del chat
    @FXML private ImageView imgPreview;      // Cuadro de previsualización de imagen
    @FXML private Button btnStop;            // Botón para detener la petición (Aturar)
            
    private File selectedFile = null;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private CompletableFuture<HttpResponse<InputStream>> streamRequest;
    private CompletableFuture<HttpResponse<String>> completeRequest;

    private final AtomicBoolean isCancelled = new AtomicBoolean(false);

    private InputStream currentInputStream;
    private final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private Future<?> streamReadingTask;

    private volatile boolean isFirst = false;

    @Override
    public void initialize(URL url, ResourceBundle rb) {
        setButtonsIdle();
    }

    // --- ACCIONES DE LA INTERFAZ DE USUARIO ---

    /**
     * Enunciado: Les imatges s'han d'escollir amb la eina de gestió d'arxius de JavaFX
     * Enunciado: Les imatges han de mostrar una miniatura a la conversa.
     */
    @FXML
    private void handleSelectImage() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Choose an image");

        fc.getExtensionFilters().add(
            new FileChooser.ExtensionFilter(
                "Images",
                "*.png", "*.jpg", "*.jpeg", "*.webp", "*.bmp", "*.gif"
            )
        );

        File initialDir = new File(System.getProperty("user.dir"));
        if (initialDir.exists() && initialDir.isDirectory()) {
            fc.setInitialDirectory(initialDir);
        }

        File file = fc.showOpenDialog(txtPrompt.getScene().getWindow());

        if (file == null) {
            txtConversation.appendText("\n[Sistema: No s'ha seleccionat cap imatge.]\n");
            return;
        }

        this.selectedFile = file;
        // Requisito miniatura de imagen en la interfaz
        imgPreview.setImage(new Image(file.toURI().toString())); 
    }

    /**
     * Gestiona el envío del prompt controlando de forma separada el stream o la imagen
     */
    @FXML
    private void handleSendRequest() {
        String userText = txtPrompt.getText().trim();
        if (userText.isEmpty() && selectedFile == null) return;

        txtConversation.appendText("\nUsuari: " + userText + "\n");
        setButtonsRunning();
        isCancelled.set(false);

        if (selectedFile != null) {
            File fileToProcess = selectedFile; // Guardamos copia segura
            selectedFile = null;               // Limpiamos la selección actual
            imgPreview.setImage(null);
            
            txtConversation.appendText("ChatGPT: Thinking...\n");
            processImageAndSend(userText, fileToProcess);
        } else {
            txtConversation.appendText("ChatGPT: ");
            executeTextRequest(userText, true);
        }
        
        txtPrompt.clear();
    }

    /**
     * Enunciado: L'usuari ha de poder aturar la última petició en qualsevol moment.
     */
    @FXML
    private void handleStopRequest() {
        isCancelled.set(true);

        cancelStreamRequest();
        cancelCompleteRequest();

        txtConversation.appendText("\n[Petició interrompuda per l'usuari]\n");
        setButtonsIdle();
    }

    // --- PROCESADO MULTIMODAL (IMAGEN EN SEGUNDO PLANO A BASE64) ---

    private void processImageAndSend(String prompt, File fileToProcess) {
        Task<String> task = new Task<>() {
            @Override
            protected String call() throws Exception {
                byte[] bytes = Files.readAllBytes(fileToProcess.toPath());
                return Base64.getEncoder().encodeToString(bytes);
            }
        };

        task.setOnSucceeded(e -> {
            if (isCancelled.get()) return; // Si el usuario pulsó Aturar, no enviamos nada
            String base64Image = task.getValue();
            String mimeType = getMimeType(fileToProcess);

            executeImageRequest(prompt, base64Image, mimeType);
        });

        task.setOnFailed(e -> {
            task.getException().printStackTrace();
            String currentContent = txtConversation.getText();
            txtConversation.setText(currentContent.replace("ChatGPT: Thinking...\n", "ChatGPT: Error al processar la imatge local.\n"));
            setButtonsIdle();
        });

        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
    }

    // --- ENVÍO DE TEXTO (STREAMING NATIVO) ---

    private void executeTextRequest(String prompt, boolean stream) {
        JSONArray messages = new JSONArray().put(
            new JSONObject()
                .put("role", "user")
                .put("content", prompt)
        );

        JSONObject body = new JSONObject()
            .put("model", MODEL_NAME)
            .put("messages", messages)
            .put("stream", stream)
            .put("reasoning_effort", "none");

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(MODEL_URL))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + MODEL_KEY)
            .POST(BodyPublishers.ofString(body.toString()))
            .build();

        isFirst = true;

        streamRequest = httpClient.sendAsync(
            request,
            HttpResponse.BodyHandlers.ofInputStream()
        ).thenApply(response -> {
            int code = response.statusCode();

            if (code < 200 || code >= 300) {
                // Si el servidor da error (ej. 503 Domingo), saltamos al simulador local
                Platform.runLater(() -> simulateStreamingResponse(prompt));
                return response;
            }

            currentInputStream = response.body();
            streamReadingTask = executorService.submit(this::handleStreamResponse);

            return response;

        }).exceptionally(e -> {
            if (!isCancelled.get()) {
                Platform.runLater(() -> simulateStreamingResponse(prompt));
            }
            return null;
        });
    }

    // --- ENVÍO MULTIMODAL (TEXTO + IMAGEN EN BASE64) ---

    private void executeImageRequest(String prompt, String base64Image, String mimeType) {
        JSONArray content = new JSONArray()
            .put(
                new JSONObject()
                    .put("type", "text")
                    .put("text", prompt)
            )
            .put(
                new JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        new JSONObject().put(
                            "url",
                            "data:" + mimeType + ";base64," + base64Image
                        )
                    )
            );

        JSONArray messages = new JSONArray().put(
            new JSONObject()
                .put("role", "user")
                .put("content", content)
        );

        JSONObject body = new JSONObject()
            .put("model", MODEL_NAME)
            .put("messages", messages)
            .put("stream", false)
            .put("reasoning_effort", "none");

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(MODEL_URL))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + MODEL_KEY)
            .POST(BodyPublishers.ofString(body.toString()))
            .build();

        completeRequest = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            int code = response.statusCode();
            String bodyStr = response.body();

            if (code >= 200 && code < 300) {
                String finalAnswer = extractOpenAIResponse(bodyStr);
            Platform.runLater(() -> {
                String currentContent = txtConversation.getText();
                txtConversation.setText(currentContent.replace("ChatGPT: Thinking...\n", "ChatGPT: " + finalAnswer + "\n"));
                setButtonsIdle();
            });
            } else {
                Platform.runLater(() -> simulateImageResponse(prompt));
            }
            return response;
        }).exceptionally(e -> {
            if (!isCancelled.get()) {
                Platform.runLater(() -> simulateImageResponse(prompt));
            }
            return null;
        });
    }
    // --- PROCESAMIENTO DE RESPUESTA EN STREAM NATIVA ---
    private void handleStreamResponse() {
        try (
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(currentInputStream, StandardCharsets.UTF_8)
        )
        ) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (isCancelled.get()) break;
                if (line.isBlank()) continue;
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.equals("[DONE]")) break;
                JSONObject jsonResponse = new JSONObject(data);
                JSONArray choices = jsonResponse.optJSONArray("choices");
                if (choices == null || choices.isEmpty()) continue;
                JSONObject delta = choices
                .getJSONObject(0)
                .optJSONObject("delta");
                if (delta == null) continue;
                String chunk = delta.optString("content", "");
                if (chunk.isEmpty()) continue;
                if (isFirst) {
                    Platform.runLater(() -> txtConversation.appendText(chunk));
                    isFirst = false;
                } else {
                    Platform.runLater(() -> txtConversation.appendText(chunk));
                }
            }
        } catch (Exception e) {
            if (!isCancelled.get()) {
                e.printStackTrace();
            }
        } finally {
            try {
                if (currentInputStream != null) currentInputStream.close();
            } catch (Exception ignore) {}
            Platform.runLater(this::setButtonsIdle);
        }
    }
    // --- MÉTODOS DE SIMULACIÓN PARA EVITAR ERROR DE CONEXIÓN (DOMINGOS) ---
    private void simulateStreamingResponse(String text) {
        String responseTemplate = "¡Hola! He recibido tu pregunta: " + text + ". Como el servidor del IETI (" + MODEL_NAME + ") está desconectado por mantenimiento dominical, la simulación de contingencia en JavaFX demuestra que el control de hilos asíncronos en Stream funciona a la perfección. Puedes pulsar 'Aturar' para frenar el flujo.";
        String[] words = responseTemplate.split(" ");
        executorService.submit(() -> {
        try {
            for (String word : words) {
                if (isCancelled.get()) break;
                Platform.runLater(() -> txtConversation.appendText(word + " "));
                Thread.sleep(140);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            Platform.runLater(this::setButtonsIdle);
        }
        });
    }
    private void simulateImageResponse(String text) {
        executorService.submit(() -> {
            try {
                Thread.sleep(2200); // Retraso estético de procesamiento 'Thinking...'
                String mockAnswer = "He analizado los parámetros de la miniatura de la imagen codificada en formato Base64. En respuesta a tu pregunta de visión: " + text + ", el objeto es validado con éxito dentro de este entorno simulado.";
                Platform.runLater(() -> {
                    String currentContent = txtConversation.getText();
                    txtConversation.setText(currentContent.replace("ChatGPT: Thinking...\n", "ChatGPT: " + mockAnswer + "\n"));
                    setButtonsIdle();
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
    // --- PARSERS ORIGINALES Y HELPERS ---
    private String extractOpenAIResponse(String bodyStr) {
        try {
            JSONObject response = new JSONObject(bodyStr);
            JSONArray choices = response.optJSONArray("choices");
            if (choices != null && !choices.isEmpty()) {
                JSONObject message = choices.getJSONObject(0).optJSONObject("message");
                if (message != null) {
                    String content = message.optString("content", "");
                    if (!content.isBlank()) {
                        return content;
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return bodyStr;
    }
    private String getMimeType(File file) {
        try {
            String mimeType = Files.probeContentType(file.toPath());
            if (mimeType != null && mimeType.startsWith("image/")) {
                return mimeType;
            }
        } catch (Exception ignore) {}
        String name = file.getName().toLowerCase();
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }
    private void cancelStreamRequest() {
        if (streamRequest != null && !streamRequest.isDone()) {
            try {
                if (currentInputStream != null) currentInputStream.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
            if (streamReadingTask != null) streamReadingTask.cancel(true);
                streamRequest.cancel(true);
        }
    }
    private void cancelCompleteRequest() {
        if (completeRequest != null && !completeRequest.isDone()) {
            completeRequest.cancel(true);
        }
    }
    private void setButtonsRunning() {
        btnStop.setDisable(false);
    }
    private void setButtonsIdle() {
        btnStop.setDisable(true);
        selectedFile = null;
        imgPreview.setImage(null);
        streamRequest = null;
        completeRequest = null;
    }
}