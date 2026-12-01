package ca.ualberta.odobot.tpg.service.impl;

import ca.ualberta.odobot.storage.impl.TrainingExemplar;

public record Prediction(long predictedLabel, TrainingExemplar exemplar, long teamId){};
