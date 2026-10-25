package com.project;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class Main extends Application {
    @Override
    public void start(Stage stage) throws Exception {
        // Asegúrate de que cargue "primary.fxml"
        FXMLLoader fxmlLoader = new FXMLLoader(getClass().getResource("/assets/primary.fxml"));
        Scene scene = new Scene(fxmlLoader.load(), 450, 520);
        stage.setTitle("Clon ChatGPT - Exercici 03");
        stage.setScene(scene);
        stage.show();
    }

    public static void main(String[] args) {
        launch();
    }
}
