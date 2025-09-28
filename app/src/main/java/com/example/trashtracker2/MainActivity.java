package com.example.trashtracker2;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Button;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import retrofit2.converter.gson.GsonConverterFactory;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.logging.HttpLoggingInterceptor;
import okhttp3.RequestBody;
//import okhttp3.Logger.HttpLoggingInterceptor;
import okhttp3.Interceptor;
import retrofit2.Call;
import retrofit2.Retrofit;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.Part;

/**
 * Main Activity to handle location fetching, camera capture, and API upload.
 *
 * NOTE: This file requires the necessary permissions and dependencies (Location, Retrofit, OkHttp)
 * to be configured in your build.gradle and AndroidManifest.xml.
 */
public class MainActivity extends AppCompatActivity {
    private static final String TAG = "TrashPhoto";
    private static final String FILE_PROVIDER_AUTHORITY = "com.example.trashtracker2.fileprovider";
    private static final String BASE_URL = "https://192.168.137.1:3000"; // !!! REPLACE with your actual API base URL !!!

    // --- Retrofit Interface (Java) ---
    interface UploadService {
        @Multipart
        @POST("/api/upload_geo_photo")
        Call<Void> uploadGeoPhoto(
                @Part MultipartBody.Part image,
                @Part("latitude") float latitude,
                @Part("longitude") float longitude
        );
    }

    private FusedLocationProviderClient fusedLocationClient;
    private String currentPhotoPath;
    private Float currentLatitude = null;
    private Float currentLongitude = null;
    private UploadService apiService;
    private Handler mainHandler; // Used to post results back to the UI thread


    // --- Activity Result Launchers ---

    // 1. Handles camera output (returns a boolean success/fail)
    private final ActivityResultLauncher<Uri> cameraLauncher = registerForActivityResult(
            new ActivityResultContracts.TakePicture(),
            result -> {
                if (result) {
                    //Toast.makeText(this, "check.", Toast.LENGTH_LONG).show();
                    // Picture was successfully taken and saved to currentPhotoPath
                    Log.d(TAG, "Photo saved to: " + currentPhotoPath);
                    // Proceed to upload if location is available
                    uploadData();
                } else {
                    Toast.makeText(this, "Camera capture cancelled or failed.", Toast.LENGTH_SHORT).show();
                    // Clean up the temp file if the capture failed
                    if (currentPhotoPath != null) {
                        new File(currentPhotoPath).delete();
                    }
                }
            }
    );
    private final ActivityResultLauncher<String> cameraPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            isGranted -> {
                if (isGranted) {
                    // Permission granted, now we can safely launch the camera
                    Log.d(TAG, "Camera permission granted.");
                    try {
                        dispatchTakePictureIntent();
                    } catch (IOException e) {
                        Log.e(TAG, "IOException after getting camera permission.", e);
                        Toast.makeText(this, "Error preparing camera.", Toast.LENGTH_SHORT).show();
                    }
                } else {
                    Toast.makeText(this, "Camera permission is required to take a photo.", Toast.LENGTH_LONG).show();
                }
            }
    );

    // 2. Handles location permission request
    private final ActivityResultLauncher<String> locationPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            isGranted -> {
                if (isGranted) {
                    // Permission granted, get location and then launch camera
                    getLastLocation();
                } else {
                    Toast.makeText(this, "Location permission is required to tag the photo.", Toast.LENGTH_LONG).show();
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Move EdgeToEdge setup here, BEFORE the first setContentView
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        // This section for padding is optional, only if you need to adjust for system bars.
        /*
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
        */

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this);
        mainHandler = new Handler(Looper.getMainLooper());
        setupApiService();

        // Button listener setup should happen AFTER the ONLY call to setContentView
        Button uploadButton = findViewById(R.id.uploadButton);
        if (uploadButton != null) {
            uploadButton.setOnClickListener(v -> checkPermissionsAndStartFlow());
        } else {
            Log.e(TAG, "Error: uploadButton not found in R.layout.activity_main");
            Toast.makeText(this, "Layout error: Upload button missing.", Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Initializes the Retrofit API service.
     */
    private void setupApiService() {
        Log.d(TAG, "setupApiService: Starting setup...");
        HttpLoggingInterceptor logging = new HttpLoggingInterceptor();
        logging.setLevel(HttpLoggingInterceptor.Level.BODY);

        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(logging)
                .build();
        Log.d(TAG, "setupApiService: OkHttpClient built.");

        if (BASE_URL == null || BASE_URL.isEmpty() || (!BASE_URL.startsWith("http://") && !BASE_URL.startsWith("https://"))) {
            Log.e(TAG, "setupApiService: Invalid BASE_URL: " + BASE_URL);
            throw new IllegalArgumentException("Invalid BASE_URL for Retrofit: " + BASE_URL);
        }

        Retrofit retrofit = new Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(client)
                // VVVVVV THIS IS THE CRUCIAL ADDITION VVVVVV
                .addConverterFactory(GsonConverterFactory.create())
                // ^^^^^^ THIS IS THE CRUCIAL ADDITION ^^^^^^
                .build();
        Log.d(TAG, "setupApiService: Retrofit built.");

        apiService = retrofit.create(UploadService.class);
        Log.d(TAG, "setupApiService: ApiService created and initialized.");
    }

    /**
     * Checks for necessary permissions and starts the location/camera/upload flow.
     */
    private void checkPermissionsAndStartFlow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            // Permission already granted, proceed
            getLastLocation();
        } else {
            // Request permission
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION);
        }
    }

    /**
     * Attempts to get the last known location.
     * Must be called ONLY after checking for LOCATION permission.
     */
    // In MainActivity.java

    private void getLastLocation() {
        //Toast.makeText(this, "Fetching location...", Toast.LENGTH_SHORT).show();

        // 🚨 IMPORTANT: Perform the permission check again here
        // to satisfy the Lint requirement and prevent a SecurityException.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {

            // This should not happen if your checkPermissionsAndStartFlow() worked,
            // but it prevents a crash if the permission is somehow revoked.
            Toast.makeText(this, "Location permission denied. Cannot fetch location.", Toast.LENGTH_LONG).show();
            return;
        }

        // Now it's safe to call getLastLocation()
        fusedLocationClient.getLastLocation()
                .addOnSuccessListener(this, location -> {
                    if (location != null) {
                        //Toast.makeText(this, "Listener Succeeded.", Toast.LENGTH_LONG).show();
                        currentLatitude = (float) location.getLatitude();
                        currentLongitude = (float) location.getLongitude();
                        Log.d(TAG, "Location fetched: Lat=" + currentLatitude + ", Lon=" + currentLongitude);
                        // Location received, now launch camera
                        try {
                            dispatchTakePictureIntent();
                        } catch (IOException e) {
                            Log.e(TAG, "Error launching camera after location success", e);
                            Toast.makeText(this, "Internal error: Failed to launch camera.", Toast.LENGTH_LONG).show();
                        }
                    } else {
                        Toast.makeText(this, "Location not found. Please try again with GPS enabled.", Toast.LENGTH_LONG).show();
                    }
                })
                .addOnFailureListener(this, e -> {
                    Toast.makeText(this, "Error getting location: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    Log.e(TAG, "Location error", e);
                });
    }

    /**
     * Creates a temporary file and launches the system camera app.
     */
    private void dispatchTakePictureIntent() throws IOException {
        // 1. Create the temporary file URI

        File photoFile = null;
        photoFile = createImageFile(this);

        // 2. Get the URI using FileProvider
        if (photoFile != null) {
            Uri photoURI = FileProvider.getUriForFile(
                    this,
                    FILE_PROVIDER_AUTHORITY,
                    photoFile
            );
            // 3. Launch the camera
            boolean result = checkAndRequestCameraPermission();
            while(!result){}
            /*while(ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED){
            }
            #Toast.makeText(this, "loopFinished",Toast.LENGTH_LONG).show();*/
            if(ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED){
            cameraLauncher.launch(photoURI);}
            else{

            }
        }
    }

    /**
     * Creates a temporary image file in the app's external storage area.
     */

    private File createImageFile(Context context) throws IOException {
        // 1. Change the storage directory to the standard Pictures directory
        //    (Requires the <external-path> XML tag below)
        // NOTE: This path is usually NOT private to the app.
        File storageDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES);

        // Fallback if getExternalFilesDir fails (e.g., no external storage mounted)
        if (storageDir == null) {
            throw new IOException("External storage directory not available.");
        }

        // ... rest of the code remains the same ...
        String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File image = File.createTempFile(
                "JPEG_" + timeStamp + "_", // Prefix
                ".jpg",                    // Suffix
                storageDir                 // Directory
        );

        currentPhotoPath = image.getAbsolutePath();
        return image;
    }

    /**
     * Executes the API upload using a background thread.
     */
    private void uploadData() {
        final Float lat = currentLatitude;
        final Float lon = currentLongitude;

        if (lat == null || lon == null) {
            Toast.makeText(this, "Upload failed: Location data is missing.", Toast.LENGTH_SHORT).show();
            return;
        }

        final File photoFile = new File(currentPhotoPath);
        if (!photoFile.exists()) {
            Toast.makeText(this, "Upload failed: Image file is missing.", Toast.LENGTH_SHORT).show();
            return;
        }

        // Start the upload task on a new thread
        new Thread(new UploadTask(lat, lon, photoFile)).start();
    }

    /**
     * Runnable class to handle the blocking network request off the main thread.
     */
    private class UploadTask implements Runnable {
        private final float latitude;
        private final float longitude;
        private final File photoFile;

        UploadTask(float lat, float lon, File file) {
            this.latitude = lat;
            this.longitude = lon;
            this.photoFile = file;
        }

        @Override
        public void run() {
            try {
                // 1. Create MultipartBody.Part for the image
                RequestBody requestFile = RequestBody.create(MediaType.parse("image/jpeg"), photoFile);
                MultipartBody.Part imagePart = MultipartBody.Part.createFormData("photo", photoFile.getName(), requestFile);

                // 2. Make the synchronous network call
                apiService.uploadGeoPhoto(
                        imagePart,
                        latitude,
                        longitude
                ).execute(); // execute() is a synchronous (blocking) call

                // 3. Update UI on main thread (Success)
                mainHandler.post(() -> {
                    Toast.makeText(MainActivity.this, "Upload successful!", Toast.LENGTH_LONG).show();
                });

            } catch (Exception e) {
                // Handle API errors or IO exceptions
                Log.e(TAG, "Upload failed: " + e.getMessage(), e);

                // 4. Update UI on main thread (Failure)
                mainHandler.post(() -> {
                    Toast.makeText(MainActivity.this, "Upload failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                // 5. Clean up the temporary file
                if (photoFile.exists()) {
                    photoFile.delete();
                    Log.d(TAG, "Temporary file deleted.");
                }
            }
        }
    }
    /**
     * Checks for camera permission and requests it if not granted.
     * If permission is already granted, it proceeds to dispatch the picture intent.
     */
    private boolean checkAndRequestCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            // Camera permission already granted
            Log.d(TAG, "Camera permission already granted, dispatching picture intent.");
            /*try {
                //dispatchTakePictureIntent();
            } catch (IOException e) {
                Log.e(TAG, "IOException when dispatching picture intent with permission.", e);
                Toast.makeText(this, "Error preparing camera.", Toast.LENGTH_SHORT).show();
            }*/
        } else if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            // Explain to the user why the permission is needed
            // You can show a dialog here if you want to provide more context
            Log.d(TAG, "Showing camera permission rationale.");
            Toast.makeText(this, "Camera access is required to take photos.", Toast.LENGTH_LONG).show();
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        } else {
            // Request the permission
            Log.d(TAG, "Requesting camera permission.");
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
        return true;
    }

}
