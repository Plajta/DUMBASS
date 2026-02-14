from tqdm import tqdm  # Optional: for a progress bar (pip install tqdm)
from paths_new import DUMBASS_Simulation


class DUMBASS_Simulation_Batch(DUMBASS_Simulation):  # Inherits from your previous class
    def run_batch(self, steps):
        """
        Runs the simulation for 'steps' seconds and returns the history.
        Does NOT visualize.
        """
        history = []

        print(f"Simulating {steps} seconds...")
        # Use tqdm for a progress bar if available, else just range
        iterator = tqdm(range(steps)) if "tqdm" in globals() else range(steps)

        for t in iterator:
            self.time = t
            self.plan_drone_moves()  # The heavy math

            # --- SNAPSHOT THE STATE ---
            # We must use .copy() or create new dicts, otherwise
            # we just save references to the final state.

            snapshot = {
                "time": t,
                "van_pos": self.get_van_pos(t),
                # Save minimal drone data
                "drones": [
                    {
                        "id": d["id"],
                        "pos": d["pos"],  # Tuple (x,y) is immutable, safe to store
                        "state": d["state"],
                        "battery": d["battery"],
                    }
                    for d in self.drones
                ],
                # Save Heatmap (Heavy! If running for hours, save this every 10th frame)
                "heatmap": self.heatmap.copy(),
            }

            history.append(snapshot)

        print("Simulation Complete.")
        return history
