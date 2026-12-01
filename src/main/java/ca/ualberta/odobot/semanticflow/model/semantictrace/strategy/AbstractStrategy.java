package ca.ualberta.odobot.semanticflow.model.semantictrace.strategy;

import ca.ualberta.odobot.storage.StorageService;

public abstract class AbstractStrategy {


    protected StorageService storageService;


    public AbstractStrategy(StorageService storageService){
        this.storageService = storageService;
    }

}
