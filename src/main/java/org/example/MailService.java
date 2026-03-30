package org.example.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

public interface MailService extends Remote {

    String login(String username) throws RemoteException;

    List<String> getInbox(String token) throws RemoteException;

    String readEmail(String token, String emailId) throws RemoteException;

    boolean deleteEmail(String token, String emailId) throws RemoteException;
}