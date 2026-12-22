package com.mallakhamb.modules.notification.infrastructure;

import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.platform.config.AppProperties;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * nodemailer.adapter.js: SMTP with the same timeouts (connect and greeting 10 s, socket 20 s). {@code secure} means TLS
 * from the first byte (port 465); otherwise STARTTLS is used when the server offers it, as nodemailer does.
 */
public final class SmtpProvider implements EmailService.Provider {

    private static final Logger log = LoggerFactory.getLogger(SmtpProvider.class);

    private final AppProperties.Email.Nodemailer config;
    private final Session session;

    public SmtpProvider(AppProperties.Email.Nodemailer config) {
        this.config = config;
        String p = config.secure() ? "mail.smtps." : "mail.smtp.";
        Properties props = new Properties();
        props.put("mail.transport.protocol", config.secure() ? "smtps" : "smtp");
        props.put(p + "host", config.host());
        props.put(p + "port", String.valueOf(config.port()));
        props.put(p + "connectiontimeout", "10000");
        props.put(p + "timeout", "20000");
        props.put(p + "writetimeout", "20000");
        props.put(p + "auth", String.valueOf(!config.user().isEmpty()));
        props.put("mail.smtp.starttls.enable", "true");
        session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(config.user(), config.password());
            }
        });
        log.atInfo()
                .addKeyValue("host", config.host())
                .addKeyValue("port", config.port())
                .addKeyValue("secure", config.secure())
                .log("Nodemailer adapter initialized");
    }

    /** The message: From (the SMTP user), To, Subject, and the text and HTML as alternatives. */
    MimeMessage message(String to, Email email) throws Exception {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(config.user()));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to));
        message.setSubject(email.subject(), StandardCharsets.UTF_8.name());
        MimeBodyPart text = new MimeBodyPart();
        text.setText(email.text(), StandardCharsets.UTF_8.name());
        MimeBodyPart html = new MimeBodyPart();
        html.setText(email.html(), StandardCharsets.UTF_8.name(), "html");
        message.setContent(new MimeMultipart("alternative", text, html));
        message.saveChanges();
        return message;
    }

    @Override
    public String send(String to, Email email) throws Exception {
        MimeMessage message = message(to, email);
        Transport.send(message);
        log.atInfo().log("Email sent via Nodemailer");
        String id = message.getMessageID();
        return id == null ? "" : id;
    }

    /** verifyConfiguration: transporter.verify(), a connect and log-in. */
    @Override
    public boolean verify() {
        try (Transport transport = session.getTransport()) {
            transport.connect();
            return true;
        } catch (Exception e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Nodemailer verification failed");
            return false;
        }
    }
}
