package network;

import config.Config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

public class PassengerClient {

    public static void main(String[] args) {
        String host = args.length >= 1 ? args[0] : Config.HOST;
        int port = Config.PORT;
        if (args.length >= 2) {
            try {
                port = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                System.err.println("Cong khong hop le, dung cong mac dinh: " + Config.PORT);
            }
        }

        System.out.println("Dang ket noi toi ElevatorServer tai " + host + ":" + port + "...");

        try (
                Socket socket = new Socket(host, port);
                BufferedReader serverIn = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter serverOut = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            AtomicBoolean connected = new AtomicBoolean(true);

            // Luong rieng nhan thong bao lien tuc tu Server, khong bi chan boi nhap ban phim
            Thread receiverThread = new Thread(() -> {
                try {
                    String serverMsg;
                    while ((serverMsg = serverIn.readLine()) != null) {
                        System.out.println("\n<< " + serverMsg);
                        System.out.print("> ");
                        System.out.flush();
                    }
                } catch (IOException e) {
                    if (connected.get()) {
                        System.out.println("\n[MAT KET NOI] Server da dong ket noi.");
                    }
                } finally {
                    connected.set(false);
                }
            }, "Client-Receiver");
            receiverThread.start();

            // Luong chinh doc lenh tu ban phim
            BufferedReader consoleIn = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8));

            String input;
            while (connected.get() && (input = consoleIn.readLine()) != null) {
                String trimmed = input.trim();
                if (trimmed.isEmpty()) {
                    System.out.print("> ");
                    continue;
                }

                serverOut.println(trimmed);

                if (trimmed.equalsIgnoreCase("QUIT")) {
                    connected.set(false);
                    break;
                }
            }

            // Doi ngan de in not dong "BYE ..." tu Server truoc khi dong socket
            receiverThread.join(1000);
            System.out.println("Da thoat PassengerClient.");
        } catch (IOException e) {
            System.err.println("Khong the ket noi toi Server (" + host + ":" + port + "): " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}