/*
 * @file
 * @brief Remote visualizer interface
 * @version $Id:$
 * @author (C) Vitamin/CAIG
 */

package app.zxtune.rpc;

import app.zxtune.rpc.TrackingStateParcel;

interface IVisualizer {
  void getSpectrum(out byte[] levels);
  @nullable TrackingStateParcel getTrackingState();
  @nullable String getPatternPresentation(int generation, int pattern);
}
