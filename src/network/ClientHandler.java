package network;

import config.Config;
import exception.InvalidFloorException;
import exception.ProtocolException;
import model.PassengerRequest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class ClientHandler implements Runnable {

    private final Socket socket;
    private final String clientName;
    private final ElevatorServer server;

    private PrintWriter out;
    private volatile boolean closed;

    public ClientHandler(Socket socket, String clientName, ElevatorServer server) {
        this.socket = socket;
        this.clientName = clientName;
        this.server = server;
        this.closed = false;
    }

    public String getClientName() {
        return clientName;
    }

    @Override
    public void run() {
        try (
                Socket clientSocket = this.socket;
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter writer = new PrintWriter(
                        new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            synchronized (this) {
                this.out = writer;
            }

            sendMessage("WELCOME " + clientName + " | Toa nha co tang " + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR);
            sendMessage("Lenh ho tro: CALL <from> <to> | STATUS | STATS | QUIT");

            String line;
            while (!closed && (line = in.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                try {
                    boolean shouldContinue = handleCommand(trimmed);
                    if (!shouldContinue) {
                        break;
                    }
                } catch (ProtocolException | InvalidFloorException e) {
                    sendMessage("ERROR " + e.getMessage());
                }
            }
        } catch (IOException e) {
            if (!closed) {
                System.out.println("[INFO] " + clientName + " dong ket noi dot ngot: " + e.getMessage());
            }
        } finally {
            synchronized (this) {
                closed = true;
                this.out = null;
            }
            server.removeClient(this);
        }
    }

    private boolean handleCommand(String commandLine) throws ProtocolException, InvalidFloorException {
        String[] parts = commandLine.split("\\s+");
        String cmd = parts[0].toUpperCase();

        switch (cmd) {
            case "CALL":
                if (parts.length != 3) {
                    throw new ProtocolException("Sai cu phap. Dung: CALL <tang_goi> <tang_den>");
                }
                int fromFloor;
                int toFloor;
                try {
                    fromFloor = Integer.parseInt(parts[1]);
                    toFloor = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    throw new ProtocolException("Tang goi va tang den phai la so nguyen. Vi du: CALL 2 7");
                }
                PassengerRequest req = server.submitRequestForClient(this, fromFloor, toFloor);
                sendMessage(String.format(
                        "OK Da ghi nhan Req#%d (%s): tang %d -> tang %d (%s). Vui long cho thang...",
                        req.requestId(), clientName, req.fromFloor(), req.toFloor(), req.direction()
                ));
                return true;

            case "STATUS":
                if (parts.length != 1) {
                    throw new ProtocolException("Sai cu phap. Dung: STATUS");
                }
                sendMessage("STATUS " + server.getStatusSummary());
                return true;

            case "STATS":
                if (parts.length != 1) {
                    throw new ProtocolException("Sai cu phap. Dung: STATS");
                }
                sendMessage("STATS " + server.getStatsSummary());
                return true;

            case "QUIT":
                if (parts.length != 1) {
                    throw new ProtocolException("Sai cu phap. Dung: QUIT");
                }
                sendMessage("BYE Tam biet " + clientName + "!");
                return false;

            default:
                throw new ProtocolException("Lenh khong hop le: '" + cmd + "'. Dung: CALL <from> <to> | STATUS | STATS | QUIT");
        }
    }

    // Dong bo gui tin de khong bi tron dong giua luong ClientHandler va luong ElevatorWorker
    public synchronized void sendMessage(String message) {
        if (!closed && out != null) {
            out.println(message);
        }
    }

    public void closeQuietly() {
        closed = true;
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }
}