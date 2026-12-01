package com.helper.server.service;

import com.helper.server.client.IAIClient;
import com.helper.server.client.telegram.ITelegramClient;
import com.helper.server.template.IJsonTemplateService;
import com.helper.server.websocket.WSHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class AbstractService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AbstractService.class);

    protected final IAIClient aiClient;
    protected final IJsonTemplateService jsonTemplateService;
    protected final WSHandler wsHandler;
    protected final ITelegramClient telegramClient;

    public AbstractService(IAIClient aiClient,
                           IJsonTemplateService jsonTemplateService,
                           WSHandler wsHandler,
                           ITelegramClient telegramClient) {
        this.aiClient = aiClient;
        this.jsonTemplateService = jsonTemplateService;
        this.wsHandler = wsHandler;
        this.telegramClient = telegramClient;
    }
}
